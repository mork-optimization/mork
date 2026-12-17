#!/usr/bin/env bash
set -euo pipefail

usage() {
    printf 'Usage: %s [--dry-run] RELEASE_VERSION NEXT_DEVELOPMENT_VERSION\n' "$0"
    printf 'Example: %s 0.23 0.24-SNAPSHOT\n' "$0"
}

prime_gpg() {
    printf 'Mork release signing check\n' | gpg --clearsign >/dev/null
}

dry_run=false
case "${1:-}" in
    -h|--help)
        usage
        exit 0
        ;;
    --dry-run)
        dry_run=true
        shift
        ;;
esac

if [[ $# -ne 2 ]]; then
    usage >&2
    exit 2
fi

release_version=$1
development_version=$2

if [[ -z "$release_version" || "$release_version" == *-SNAPSHOT ]]; then
    printf 'Release version must be non-empty and must not end in -SNAPSHOT: %s\n' "$release_version" >&2
    exit 2
fi
if [[ "$development_version" != *-SNAPSHOT ]]; then
    printf 'Next development version must end in -SNAPSHOT: %s\n' "$development_version" >&2
    exit 2
fi

if [[ -n "$(git status --porcelain)" ]]; then
    printf 'The working tree must be clean before releasing:\n' >&2
    git status --short >&2
    exit 1
fi

tag="mork-parent-$release_version"
printf 'Release version:          %s\n' "$release_version"
printf 'Next development version: %s\n' "$development_version"
printf 'SCM tag:                  %s\n' "$tag"
printf 'Dry run:                  %s\n' "$dry_run"

prepare_arguments=(
    -B
    "-DreleaseVersion=$release_version"
    "-DdevelopmentVersion=$development_version"
    "-Dtag=$tag"
    -Darguments=-DskipITs
)

if [[ "$dry_run" == true ]]; then
    prepare_arguments+=(-DdryRun=true)
    printf 'Dry-run files will remain available for inspection. Clean them with ./mvnw release:clean.\n'
else
    if [[ "$(git branch --show-current)" != master ]]; then
        printf 'Run the release from the master branch.\n' >&2
        exit 1
    fi
    if ! remote_master=$(git ls-remote --exit-code origin refs/heads/master | cut -f1); then
        printf 'Could not verify origin/master.\n' >&2
        exit 1
    fi
    if [[ "$(git rev-parse HEAD)" != "$remote_master" ]]; then
        printf 'Local master and origin/master must point to the same commit before releasing.\n' >&2
        exit 1
    fi
    prime_gpg
fi

./mvnw "${prepare_arguments[@]}" release:clean release:prepare

if [[ "$dry_run" == false ]]; then
    # Preparation can outlast the GPG agent's passphrase cache.
    prime_gpg
    ./mvnw -B -DreleaseProfiles=release "-Darguments=-DskipTests -DskipITs" release:perform
fi
