// SPDX-FileCopyrightText: © 2020 Olivier Meunier <olivier@neokraft.net>
//
// SPDX-License-Identifier: AGPL-3.0-only

package zipfs

import (
	"archive/zip"
	"bytes"
	"io"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/gabriel-vasile/mimetype"
)

// HTTPZipFile serves a zip file as an HTTP directory (without listing)
// It properly handles If-Modified-Since header and can serve the compressed
// content when deflate is in Accept-Encoding and the content is compressed
// with deflate.
type HTTPZipFile string

type serveOption func(w http.ResponseWriter, status int)

func (f HTTPZipFile) ServeHTTP(w http.ResponseWriter, r *http.Request, options ...serveOption) {
	if r.Method != "GET" && r.Method != "HEAD" {
		w.WriteHeader(http.StatusMethodNotAllowed)
		return
	}

	filename := r.URL.Path
	zr, err := zip.OpenReader(string(f))
	if err != nil {
		f.error(w, err)
		return
	}
	defer zr.Close()

	zf, err := f.getEntry(filename, zr)
	if err != nil {
		f.error(w, err)
		return
	}

	f.serveEntry(w, r, zf, options...)
}

// getEntry returns a zip file entry. It must be.
func (f HTTPZipFile) getEntry(name string, zr *zip.ReadCloser) (*zip.File, error) {
	for _, x := range zr.File {
		if x.Name == name && !x.FileInfo().IsDir() {
			return x, nil
		}
	}
	return nil, os.ErrNotExist
}

func (f HTTPZipFile) serveEntry(w http.ResponseWriter, r *http.Request, zf *zip.File, options ...serveOption) {
	if f.checkIfModifiedSince(r, zf.Modified.UTC()) {
		applyOptions(options, w, http.StatusNotModified)
		w.WriteHeader(http.StatusNotModified)
		return
	}

	w.Header().Set("Last-Modified", zf.Modified.UTC().Format(http.TimeFormat))

	// A stored entry (video, image, audio, PDF) can be read straight out of
	// the archive with a single file handle, avoiding opening and decompressing
	// the zip entry twice while providing full HTTP Range / 206 support.
	if zf.Method == zip.Store {
		fh, err := os.Open(string(f))
		if err != nil {
			f.error(w, err, options...)
			return
		}
		defer fh.Close() //nolint:errcheck

		offset, err := zf.DataOffset()
		if err != nil {
			f.error(w, err, options...)
			return
		}

		sr := io.NewSectionReader(fh, offset, int64(zf.UncompressedSize64))
		mtype, err := mimetype.DetectReader(sr)
		if err != nil {
			f.error(w, err, options...)
			return
		}
		if _, err := sr.Seek(0, io.SeekStart); err != nil {
			f.error(w, err, options...)
			return
		}

		w.Header().Set("Content-Type", mtype.String())
		applyOptions(options, w, http.StatusOK)
		http.ServeContent(w, r, zf.Name, zf.Modified.UTC(), sr)
		return
	}

	fp, err := zf.Open()
	if err != nil {
		f.error(w, err, options...)
		return
	}
	defer fp.Close() //nolint:errcheck

	// Sniff the content
	buf := new(bytes.Buffer)
	mtype, err := mimetype.DetectReader(io.TeeReader(fp, buf))
	if err != nil {
		f.error(w, err, options...)
		return
	}

	w.Header().Set("Content-Type", mtype.String())

	ae := r.Header.Get("Accept-Encoding")

	if r.Method == "HEAD" {
		applyOptions(options, w, http.StatusOK)
		w.WriteHeader(http.StatusOK)
		return
	}

	// Directly send the compressed data when possible
	if strings.Contains(ae, "deflate") && zf.Method == zip.Deflate {
		w.Header().Set("Content-Encoding", "deflate")
		w.Header().Set("Content-Length", strconv.FormatUint(zf.CompressedSize64, 10))

		cfp, err := zf.OpenRaw()
		if err != nil {
			f.error(w, err, options...)
			return
		}

		applyOptions(options, w, http.StatusOK)
		w.WriteHeader(http.StatusOK)
		// Client disconnects (EPIPE, ECONNRESET, HTTP/2 stream cancel) during
		// response streaming are normal network conditions and must not panic.
		_, _ = io.Copy(w, cfp)
		return
	}

	w.Header().Set("Content-Length", strconv.FormatUint(zf.UncompressedSize64, 10))
	applyOptions(options, w, http.StatusOK)
	w.WriteHeader(http.StatusOK)
	_, _ = io.Copy(w, io.MultiReader(buf, fp))
}

func (f HTTPZipFile) error(w http.ResponseWriter, err error, options ...serveOption) {
	status := http.StatusInternalServerError
	if os.IsNotExist(err) {
		status = http.StatusNotFound
	}

	applyOptions(options, w, status)
	http.Error(w, http.StatusText(status), status)
}

func (f HTTPZipFile) checkIfModifiedSince(r *http.Request, modtime time.Time) bool {
	ius := r.Header.Get("If-Modified-Since")
	if ius == "" {
		return false
	}
	t, err := http.ParseTime(ius)
	if err != nil {
		return false
	}

	modtime = modtime.Truncate(time.Second)
	if modtime.Before(t) || modtime.Equal(t) {
		return true
	}
	return false
}

func applyOptions(options []serveOption, w http.ResponseWriter, status int) {
	for _, f := range options {
		f(w, status)
	}
}
