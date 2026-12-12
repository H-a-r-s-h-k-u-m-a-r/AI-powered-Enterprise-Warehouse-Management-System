#!/bin/sh
set -eu

if [ "$#" -ne 1 ]; then
    printf 'Usage: %s <installation-directory>\n' "$0" >&2
    exit 2
fi

maven_home=$1
archive=$(mktemp)
trap 'rm -f "$archive"' EXIT
maven_path=org/apache/maven/apache-maven/3.9.16/apache-maven-3.9.16-bin.tar.gz
for url in "https://repo.maven.apache.org/maven2/$maven_path" \
    "https://maven-central.storage-download.googleapis.com/maven2/$maven_path" \
    https://archive.apache.org/dist/maven/maven-3/3.9.16/binaries/apache-maven-3.9.16-bin.tar.gz; do
    if wget --quiet --tries=2 --timeout=15 "$url" -O "$archive" &&
        printf '%s  %s\n' 831a8591fe20c8243b1dbe7d71e3244f31d1665b0804b2e825e38cbbe5ce0cafb8338851f90780735568773e0a6cd07bbec107cda0b896b008b861075358b6f6 "$archive" | sha512sum -c -; then
        mkdir -p "$maven_home"
        tar -xzf "$archive" --strip-components=1 -C "$maven_home"
        exit 0
    fi
done
printf 'Could not retrieve the verified Apache Maven 3.9.16 distribution.\n' >&2
exit 1
