// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package img

import (
	"bytes"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"testing"

	"github.com/stretchr/testify/require"
)

func TestNonStandardImageMIMEAliases(t *testing.T) {
	src := image.NewRGBA(image.Rect(0, 0, 16, 16))
	src.Set(0, 0, color.RGBA{R: 255, G: 0, B: 0, A: 255})

	var jpgBuf bytes.Buffer
	require.NoError(t, jpeg.Encode(&jpgBuf, src, nil))

	for _, ct := range []string{"image/jpg", "image/pjpeg", "image/jpg; charset=binary", "IMAGE/JPG"} {
		im, err := New(ct, bytes.NewReader(jpgBuf.Bytes()))
		require.NoError(t, err, "contentType=%s", ct)
		require.Equal(t, uint(16), im.Width())
		require.Equal(t, uint(16), im.Height())
		require.NoError(t, im.Close())
	}

	var pngBuf bytes.Buffer
	require.NoError(t, png.Encode(&pngBuf, src))

	im, err := New("image/x-png", bytes.NewReader(pngBuf.Bytes()))
	require.NoError(t, err)
	require.Equal(t, uint(16), im.Width())
	require.NoError(t, im.Close())

	_, err = New("application/octet-stream", bytes.NewReader([]byte("nope")))
	require.EqualError(t, err, "no img handler for application/octet-stream")
}
