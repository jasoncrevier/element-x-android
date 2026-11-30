# Element X, patched

Builds of [Element X Android](https://github.com/element-hq/element-x-android) with a small patch on top.
Install from the [Releases](../../releases) page (for example with Obtainium).

## The patch

`patches/0001-badge-push-clearing.patch`: when you read a room on another device, the homeserver sends a
badge-only push. Upstream Element X drops it, so the phone keeps showing the notification until the app
is opened. With the patch, the app syncs the rooms it has notifications for and clears the ones that are
now read. Its source is the `badge-push-clearing` branch.

## How builds happen

`.github/workflows/patched-release.yml` runs daily. When upstream tags a new stable release (`vYY.MM.N`)
it checks out that tag, applies `patches/*.patch`, runs the push unit tests, builds the F-Droid release
APK (arm64), signs it with this fork's key and publishes release `vYY.MM.N-patched`.
Run it by hand from the Actions tab (optionally with a tag, or "force" to rebuild).

If a patch stops applying, the run fails. Then rebase `badge-push-clearing` onto the new tag, and
regenerate the patch with `git format-patch -1 --stdout > patches/0001-badge-push-clearing.patch`.

These builds are signed with a different key from Element's, so they can't update an Element-signed
install (uninstall that first). Once upstream fixes this, delete the workflow and go back to upstream.
