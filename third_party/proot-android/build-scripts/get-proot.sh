#!/bin/bash

set -e
shopt -s nullglob

. ./config

cd "$BUILD_DIR"

if [ -d "proot-$PROOT_V" ] ; then exit 0 ; fi

wget -O - "https://github.com/green-green-avk/proot/archive/v$PROOT_V.tar.gz" | tar -xzv

# Local patches applied on top of the upstream tarball.  They make the
# link2symlink extension serialize its host side bookkeeping and stop failing
# unrelated guest syscalls (the spurious ENOENT that breaks npm's cacache).
for PATCH_FILE in "$BASE_DIR"/patches/*.patch; do
	[ -e "$PATCH_FILE" ] || continue
	echo "Applying $PATCH_FILE"
	patch -p1 -d "proot-$PROOT_V" < "$PATCH_FILE"
done
