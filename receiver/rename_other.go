//go:build (!darwin || !cgo) && !windows

package main

import "os"

func exclusiveRename(from, to string) error { return os.Link(from, to) }
