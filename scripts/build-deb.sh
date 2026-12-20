#!/bin/bash
# Builds a chiaki-ng .deb against the distribution's Qt, libplacebo and SDL.
# Run it as root in a debian:trixie container: the package installs on Debian 13 (trixie) and newer
# and on Ubuntu 25.04 and newer. Older releases ship a libplacebo that is too old (< 7.349).
# FFmpeg is built and linked statically, as in the AppImage, so it gets the same patches and hwaccels.
#
# usage: build-deb.sh [output dir]
# DEB_MAINTAINER sets the package's Maintainer field.
set -euxo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
repo="$(pwd)"
out_dir="$(realpath -m "${1:-deb}")"
maintainer="${DEB_MAINTAINER:-chiaki-ng <chiaki-ng@users.noreply.github.com>}"
homepage="https://github.com/${GITHUB_REPOSITORY:-chiaki-ng/chiaki-ng}"

export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends \
	build-essential cmake ninja-build meson nasm pkg-config git ca-certificates curl \
	patchelf file dpkg-dev binutils \
	python3 python3-protobuf protobuf-compiler \
	qt6-base-dev qt6-base-private-dev qt6-declarative-dev qt6-svg-dev qt6-webengine-dev \
	libplacebo-dev libvulkan-dev libdrm-dev libva-dev liblcms2-dev libxkbcommon-dev \
	libopus-dev libssl-dev libspeexdsp-dev libfftw3-dev libhidapi-dev libudev-dev libevdev-dev \
	libsdl2-dev libjson-c-dev libminiupnpc-dev libevent-dev

# the checkout belongs to the runner's user, not to root in the container
git config --global --add safe.directory '*'

# FFmpeg, statically linked into chiaki (installs into /usr of this container only)
deps_dir=build_deb_deps
rm -rf "${deps_dir}" && mkdir -p "${deps_dir}"
scripts/build-ffmpeg.sh "${deps_dir}"

# purge leftover proto/nanopb_pb2.py which may have been created with another protobuf version
rm -fv third-party/nanopb/generator/proto/nanopb_pb2.py

rm -rf build_deb
cmake -S . -B build_deb -GNinja \
	-DCMAKE_BUILD_TYPE=Release \
	-DCMAKE_INSTALL_PREFIX=/usr \
	-DCHIAKI_ENABLE_TESTS=ON \
	-DCHIAKI_ENABLE_CLI=OFF \
	-DCHIAKI_ENABLE_GUI=ON \
	-DCHIAKI_GUI_ENABLE_SDL_GAMECONTROLLER=ON
ninja -C build_deb
build_deb/test/chiaki-unit

stage="${repo}/build_deb/stage"
DESTDIR="${stage}" ninja -C build_deb install

# Package only what the app needs: the install also stages the headers and static libraries of
# the bundled submodules (curl, cpp-steam-tools), which do not belong in a system package.
# dpkg-shlibdeps treats debian/<package> as the package being built, so its private library
# below needs no shlibs entry.
work="${repo}/build_deb/debpkg"
pkg="${work}/debian/chiaki-ng"
rm -rf "${work}"
mkdir -p "${pkg}/DEBIAN" "${pkg}/usr/bin" "${pkg}/usr/lib/chiaki-ng" "${pkg}/usr/share/doc/chiaki-ng"

install -m755 "${stage}/usr/bin/chiaki" "${pkg}/usr/bin/chiaki"
steam_tools="$(find "${stage}" -name 'libcpp-steam-tools.so*' -type f | head -n1)"
if [ -n "${steam_tools}" ]; then
	install -m644 "${steam_tools}" "${pkg}/usr/lib/chiaki-ng/"
	patchelf --set-rpath '$ORIGIN/../lib/chiaki-ng' "${pkg}/usr/bin/chiaki"
fi
cp -a "${stage}/usr/share/applications" "${stage}/usr/share/icons" "${stage}/usr/share/metainfo" "${pkg}/usr/share/"
install -m644 COPYING "${pkg}/usr/share/doc/chiaki-ng/copyright"
find "${pkg}/usr/bin" "${pkg}/usr/lib" -type f -exec strip --strip-unneeded {} +

version_major="$(grep -E 'set\(CHIAKI_VERSION_MAJOR' CMakeLists.txt | grep -Eo '[0-9]+')"
version_minor="$(grep -E 'set\(CHIAKI_VERSION_MINOR' CMakeLists.txt | grep -Eo '[0-9]+')"
version_patch="$(grep -E 'set\(CHIAKI_VERSION_PATCH' CMakeLists.txt | grep -Eo '[0-9]+')"
version="${version_major}.${version_minor}.${version_patch}"
arch="$(dpkg --print-architecture)"

printf 'Source: chiaki-ng\n\nPackage: chiaki-ng\nArchitecture: any\n' > "${work}/debian/control"
shlib_args=(-e"debian/chiaki-ng/usr/bin/chiaki")
for lib in "${pkg}"/usr/lib/chiaki-ng/*.so*; do
	[ -e "${lib}" ] && shlib_args+=(-e"debian/chiaki-ng/usr/lib/chiaki-ng/$(basename "${lib}")")
done
shlibs_depends="$(cd "${work}" && dpkg-shlibdeps -O -ldebian/chiaki-ng/usr/lib/chiaki-ng "${shlib_args[@]}" \
	| sed -n 's/^shlibs:Depends=//p')"

# Loaded at runtime (QML imports, Qt plugins), so dpkg-shlibdeps cannot see them
runtime_depends=(
	qml6-module-qtcore
	qml6-module-qtqml-workerscript
	qml6-module-qtquick
	qml6-module-qtquick-controls
	qml6-module-qtquick-dialogs
	qml6-module-qtquick-layouts
	qml6-module-qtquick-templates
	qml6-module-qtquick-window
	qml6-module-qtwebengine
	qt6-qpa-plugins
)
runtime_recommends=(qt6-wayland qt6-svg-plugins mesa-vulkan-drivers)
# A wrong name here would make the package uninstallable, so check each one exists
for dep in "${runtime_depends[@]}" "${runtime_recommends[@]}"; do
	apt-cache show "${dep}" > /dev/null
done

installed_size="$(du -sk --exclude=DEBIAN "${pkg}" | cut -f1)"
cat > "${pkg}/DEBIAN/control" << EOF
Package: chiaki-ng
Version: ${version}
Architecture: ${arch}
Maintainer: ${maintainer}
Installed-Size: ${installed_size}
Depends: ${shlibs_depends}, $(IFS=,; echo "${runtime_depends[*]}" | sed 's/,/, /g')
Recommends: $(IFS=,; echo "${runtime_recommends[*]}" | sed 's/,/, /g')
Section: games
Priority: optional
Homepage: ${homepage}
Description: Open source PlayStation Remote Play client
 chiaki-ng is the next generation of Chiaki, a free and open source client
 for PlayStation 4 and PlayStation 5 Remote Play, over the local network
 or over the internet through PSN.
EOF

mkdir -p "${out_dir}"
deb="${out_dir}/chiaki-ng_${version}_${arch}.deb"
dpkg-deb --build --root-owner-group -Zxz "${pkg}" "${deb}"
dpkg-deb --info "${deb}"
dpkg-deb --contents "${deb}"
echo "${deb}"
