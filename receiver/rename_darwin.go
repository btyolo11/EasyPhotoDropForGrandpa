package main

/*
#include <stdio.h>
#include <stdlib.h>
#include <errno.h>
static int install(const char *from, const char *to) {
 if (renamex_np(from, to, RENAME_EXCL) == 0) return 0;
 return errno;
}
*/
import "C"

import (
	"syscall"
	"unsafe"
)

func exclusiveRename(from, to string) error {
	a, b := C.CString(from), C.CString(to)
	defer C.free(unsafe.Pointer(a))
	defer C.free(unsafe.Pointer(b))
	if code := C.install(a, b); code != 0 {
		return syscall.Errno(code)
	}
	return nil
}
