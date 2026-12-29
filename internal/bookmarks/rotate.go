// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package bookmarks

import (
	"archive/zip"
	"bytes"
	"errors"
	"image"
	"image/jpeg"
	"image/png"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// RotateResource rotates a cover ("cover") or an archived image inside the
// bookmark zip archive ("img/..." or "_resources/...") clockwise by 90, 180, or 270 degrees.
func (b *Bookmark) RotateResource(target string, angle int) error {
	norm := ((angle % 360) + 360) % 360
	if norm != 90 && norm != 180 && norm != 270 {
		return errors.New("旋转角度仅支持 90、180 或 270 度")
	}

	p := b.GetFilePath()
	if p == "" {
		return os.ErrNotExist
	}

	targets := make(map[string]string) // zip entry name -> b.Files key (optional)
	if target == "cover" {
		for _, key := range []string{"image", "thumbnail"} {
			if f, ok := b.Files[key]; ok && f != nil && f.Name != "" {
				targets[f.Name] = key
			}
		}
		if len(targets) == 0 {
			return errors.New("该书签当前没有封面图片")
		}
	} else {
		clean := strings.TrimPrefix(strings.TrimPrefix(strings.TrimSpace(target), "./"), "/")
		if !strings.HasPrefix(clean, "img/") && !strings.HasPrefix(clean, ResourceDirName()+"/") {
			return errors.New("不支持旋转该资源路径")
		}
		targets[clean] = ""
	}

	zr, err := zip.OpenReader(p)
	if err != nil {
		return err
	}

	tmp, err := os.CreateTemp(filepath.Dir(p), "rotate-*.zip")
	if err != nil {
		_ = zr.Close()
		return err
	}
	tmpName := tmp.Name()
	zw := zip.NewWriter(tmp)

	rotatedCount := 0
	newSizes := make(map[string][2]int)

	for _, entry := range zr.File {
		key, shouldRotate := targets[entry.Name]
		if !shouldRotate {
			rc, err := entry.OpenRaw()
			if err != nil {
				_ = zw.Close()
				_ = tmp.Close()
				_ = zr.Close()
				_ = os.Remove(tmpName)
				return err
			}
			hdr := entry.FileHeader
			w, err := zw.CreateRaw(&hdr)
			if err != nil {
				_ = zw.Close()
				_ = tmp.Close()
				_ = zr.Close()
				_ = os.Remove(tmpName)
				return err
			}
			if _, err := io.Copy(w, rc); err != nil {
				_ = zw.Close()
				_ = tmp.Close()
				_ = zr.Close()
				_ = os.Remove(tmpName)
				return err
			}
			continue
		}

		rc, err := entry.Open()
		if err != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return err
		}
		raw, readErr := io.ReadAll(rc)
		_ = rc.Close()
		if readErr != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return readErr
		}

		src, _, err := image.Decode(bytes.NewReader(raw))
		if err != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return errors.New("无法解码图片格式")
		}

		rot := rotateImage(src, norm)
		var buf bytes.Buffer
		lower := strings.ToLower(entry.Name)
		if strings.HasSuffix(lower, ".png") {
			err = png.Encode(&buf, rot)
		} else {
			err = jpeg.Encode(&buf, rot, &jpeg.Options{Quality: 90})
		}
		if err != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return err
		}

		w, err := zw.CreateHeader(&zip.FileHeader{
			Name:     entry.Name,
			Method:   zip.Deflate,
			Modified: time.Now(),
		})
		if err != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return err
		}
		if _, err := w.Write(buf.Bytes()); err != nil {
			_ = zw.Close()
			_ = tmp.Close()
			_ = zr.Close()
			_ = os.Remove(tmpName)
			return err
		}

		bounds := rot.Bounds()
		if key != "" {
			newSizes[key] = [2]int{bounds.Dx(), bounds.Dy()}
		}
		rotatedCount++
	}

	if err := zw.Close(); err != nil {
		_ = tmp.Close()
		_ = zr.Close()
		_ = os.Remove(tmpName)
		return err
	}
	if err := tmp.Close(); err != nil {
		_ = zr.Close()
		_ = os.Remove(tmpName)
		return err
	}
	_ = zr.Close()

	if rotatedCount == 0 {
		_ = os.Remove(tmpName)
		return errors.New("归档中未找到目标图片")
	}

	if err := os.Rename(tmpName, p); err != nil {
		_ = os.Remove(tmpName)
		return err
	}

	update := map[string]any{"updated": time.Now().UTC()}
	if len(newSizes) > 0 && b.Files != nil {
		for key, sz := range newSizes {
			if f, ok := b.Files[key]; ok && f != nil {
				f.Size = sz
			}
		}
		update["files"] = b.Files
	}
	return b.Update(update)
}

func rotateImage(src image.Image, angle int) image.Image {
	b := src.Bounds()
	w, h := b.Dx(), b.Dy()
	switch angle {
	case 90:
		dst := image.NewNRGBA(image.Rect(0, 0, h, w))
		for y := 0; y < h; y++ {
			for x := 0; x < w; x++ {
				dst.Set(h-1-y, x, src.At(b.Min.X+x, b.Min.Y+y))
			}
		}
		return dst
	case 180:
		dst := image.NewNRGBA(image.Rect(0, 0, w, h))
		for y := 0; y < h; y++ {
			for x := 0; x < w; x++ {
				dst.Set(w-1-x, h-1-y, src.At(b.Min.X+x, b.Min.Y+y))
			}
		}
		return dst
	case 270:
		dst := image.NewNRGBA(image.Rect(0, 0, h, w))
		for y := 0; y < h; y++ {
			for x := 0; x < w; x++ {
				dst.Set(y, w-1-x, src.At(b.Min.X+x, b.Min.Y+y))
			}
		}
		return dst
	default:
		return src
	}
}
