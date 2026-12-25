#!/usr/bin/env bash
set -euo pipefail

VERSION="5.6.0"
ARCHIVE_NAME="Nunu-v${VERSION}-Special-Combined.tar.gz"
ARCHIVE_URL="https://github.com/gaigaihyuvietsub/Nunu/raw/refs/heads/main/downloads/${ARCHIVE_NAME}"
EXPECTED_SHA256="bd48a94f5ca76698f333e7caa85d5567988e5da0044b3d9cfb411737c9fc207e"
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
INSTALL_DIR="${NUNU_INSTALL_DIR:-$HOME/.local/bin}"
TEMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TEMP_DIR"' EXIT

for command in tar sha256sum install; do
  if ! command -v "$command" >/dev/null 2>&1; then
    printf 'Thiếu lệnh cần thiết: %s\n' "$command" >&2
    exit 1
  fi
done

ARCHIVE="${1:-$SCRIPT_DIR/downloads/$ARCHIVE_NAME}"
if [[ ! -f "$ARCHIVE" ]]; then
  if ! command -v curl >/dev/null 2>&1; then
    printf 'Không tìm thấy gói %s và máy chưa có curl để tải.\n' "$ARCHIVE_NAME" >&2
    exit 1
  fi
  ARCHIVE="$TEMP_DIR/$ARCHIVE_NAME"
  curl --fail --location --silent --show-error "$ARCHIVE_URL" --output "$ARCHIVE"
fi

ACTUAL_SHA256="$(sha256sum "$ARCHIVE" | cut -d' ' -f1)"
if [[ "$ACTUAL_SHA256" != "$EXPECTED_SHA256" ]]; then
  printf 'Checksum gói tải không khớp; dừng cài đặt.\n' >&2
  exit 1
fi

LAUNCHER="$TEMP_DIR/nunu"
tar -xOzf "$ARCHIVE" ./linux/nunu-5.6-linux > "$LAUNCHER"
install -d "$INSTALL_DIR"
install -m 755 "$LAUNCHER" "$INSTALL_DIR/nunu"

printf 'Đã cài Nunu %s vào %s/nunu\n' "$VERSION" "$INSTALL_DIR"
if ! command -v java >/dev/null 2>&1; then
  printf 'Lưu ý: cần cài Java để chạy backend của Nunu.\n' >&2
fi
case ":$PATH:" in
  *":$INSTALL_DIR:"*) ;;
  *) printf 'Thêm thư mục này vào PATH nếu chưa có: %s\n' "$INSTALL_DIR" ;;
esac
printf 'Thử lệnh: nunu --help\n'
