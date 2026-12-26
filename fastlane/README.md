fastlane documentation
----

# Installation

Make sure you have the latest version of the Xcode command line tools installed:

```sh
xcode-select --install
```

For _fastlane_ installation instructions, see [Installing _fastlane_](https://docs.fastlane.tools/#installing-fastlane)

# Available Actions

## Android

### android screenshots

```sh
[bundle exec] fastlane android screenshots
```

Capture raw screenshots using screengrab and process them into framed & styled screenshots

### android capture

```sh
[bundle exec] fastlane android capture
```

Capture ONLY raw screenshots on the emulator (without post-processing)

### android process

```sh
[bundle exec] fastlane android process
```

Run only screenshot post-processing layout engine

----

This README.md is auto-generated and will be re-generated every time [_fastlane_](https://fastlane.tools) is run.

More information about _fastlane_ can be found on [fastlane.tools](https://fastlane.tools).

The documentation of _fastlane_ can be found on [docs.fastlane.tools](https://docs.fastlane.tools).
