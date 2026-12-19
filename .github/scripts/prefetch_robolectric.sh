#!/usr/bin/env bash
set -euo pipefail

# Pre-fetches the Robolectric Android instrumented runtime JAR into ~/.m2/repository
# with curl retries and SHA-512 verification to avoid flaky single-shot downloads via
# Robolectric's MavenArtifactFetcher (HttpURLConnection) during parallel Gradle tests.

GROUP_PATH="org/robolectric/android-all-instrumented"
ARTIFACT_ID="android-all-instrumented"
DEFAULT_VERSION="16-robolectric-13921718-i7"
DEFAULT_JAR_SHA512="0576318b89abb0a1c9a760a61bb68ccd2d509b33164b8265d6b1fb587a4b7629e1e805b6c7f8fbefab94fc03c8db8100b1d4856a32728803c242d2677aa7ec76"
DEFAULT_POM_SHA512="1638998c677480fb21c074cc66ce286123f581b6c6a9c7b82fdc13f2b1f3ae806bcadb790c8fb73c2606e63bcef71ef9e26c75e874bf94a02caf028a098333d6"

VERSION="${ROBOLECTRIC_SDK_VERSION:-${DEFAULT_VERSION}}"
M2_REPO="${ROBOLECTRIC_M2_REPO:-${HOME}/.m2/repository}"
DEST_DIR="${M2_REPO}/${GROUP_PATH}/${VERSION}"

REPOS=(
  "https://repo.maven.apache.org/maven2"
  "https://repo1.maven.org/maven2"
)

TMP_DIR=""
cleanup() {
  if [[ -n "${TMP_DIR}" && -d "${TMP_DIR}" ]]; then
    rm -rf "${TMP_DIR}"
  fi
}
trap cleanup EXIT

compute_sha512() {
  local file="$1"
  if command -v sha512sum >/dev/null 2>&1; then
    sha512sum "${file}" | awk '{print tolower($1)}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 512 "${file}" | awk '{print tolower($1)}'
  else
    echo "ERROR: Neither sha512sum nor shasum is available." >&2
    exit 1
  fi
}

is_valid_sha512_hex() {
  local value="$1"
  [[ "${value}" =~ ^[0-9a-f]{128}$ ]]
}

read_sha512_file() {
  local sha_file="$1"
  tr -d '[:space:]' < "${sha_file}" | tr '[:upper:]' '[:lower:]'
}

verify_artifact() {
  local data_file="$1"
  local sha_file="$2"
  local pinned_sha="$3"

  [[ -s "${data_file}" && -s "${sha_file}" ]] || return 1

  local expected
  expected="$(read_sha512_file "${sha_file}")"
  is_valid_sha512_hex "${expected}" || return 1

  if [[ -n "${pinned_sha}" && "${expected}" != "${pinned_sha}" ]]; then
    return 1
  fi

  local actual
  actual="$(compute_sha512 "${data_file}")"
  [[ "${actual}" == "${expected}" ]]
}

download_with_fallback() {
  local filename="$1"
  local output_file="$2"
  local rel_path="${GROUP_PATH}/${VERSION}/${filename}"

  for repo in "${REPOS[@]}"; do
    local url="${repo}/${rel_path}"
    echo "Downloading ${url}"
    if curl \
      --fail \
      --location \
      --silent \
      --show-error \
      --retry 5 \
      --retry-all-errors \
      --retry-delay 5 \
      --connect-timeout 30 \
      --max-time 300 \
      --output "${output_file}" \
      "${url}"; then
      return 0
    fi
    echo "WARN: Failed to download from ${repo}, trying next mirror if available." >&2
  done

  echo "ERROR: Exhausted mirrors downloading ${filename}." >&2
  return 1
}

fetch_if_needed() {
  local ext="$1"
  local pinned_sha="$2"
  local base_name="${ARTIFACT_ID}-${VERSION}.${ext}"
  local target_file="${DEST_DIR}/${base_name}"
  local target_sha="${target_file}.sha512"

  if verify_artifact "${target_file}" "${target_sha}" "${pinned_sha}"; then
    echo "Verified cached ${base_name} (SHA-512 OK)."
    return 0
  fi

  mkdir -p "${DEST_DIR}"
  if [[ -z "${TMP_DIR}" ]]; then
    TMP_DIR="$(mktemp -d "${DEST_DIR}/.prefetch.XXXXXX")"
  fi

  local tmp_file="${TMP_DIR}/${base_name}"
  local tmp_sha="${TMP_DIR}/${base_name}.sha512"

  download_with_fallback "${base_name}.sha512" "${tmp_sha}"
  download_with_fallback "${base_name}" "${tmp_file}"

  if ! verify_artifact "${tmp_file}" "${tmp_sha}" "${pinned_sha}"; then
    echo "ERROR: SHA-512 verification failed for ${base_name}." >&2
    exit 1
  fi

  mv -f "${tmp_sha}" "${target_sha}"
  mv -f "${tmp_file}" "${target_file}"
  echo "Fetched and verified ${base_name}."
}

expected_jar_sha=""
expected_pom_sha=""
if [[ "${VERSION}" == "${DEFAULT_VERSION}" ]]; then
  expected_jar_sha="${DEFAULT_JAR_SHA512}"
  expected_pom_sha="${DEFAULT_POM_SHA512}"
fi

fetch_if_needed "pom" "${expected_pom_sha}"
fetch_if_needed "jar" "${expected_jar_sha}"
