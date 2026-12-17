# The Sharded Unigrid Treechain Network
[![Hedgehog build status](https://github.com/unigrid-project/hedgehog/actions/workflows/build.yml/badge.svg)](https://github.com/unigrid-project/hedgehog/actions/workflows/build.yml)
[![Latest release](https://img.shields.io/github/v/release/unigrid-project/hedgehog)](https://github.com/unigrid-project/hedgehog/releases/latest)
[![Test coverage](https://img.shields.io/endpoint?url=https%3A%2F%2Fraw.githubusercontent.com%2Funigrid-project%2Fhedgehog%2Fbadges%2Fcoverage.json)](https://github.com/unigrid-project/hedgehog/actions/workflows/build.yml)
[![Lines of code](https://img.shields.io/endpoint?url=https%3A%2F%2Fghloc.vercel.app%2Fapi%2Funigrid-project%2Fhedgehog%2Fbadge)](https://github.com/unigrid-project/hedgehog)
[![Commit activity](https://img.shields.io/github/commit-activity/w/unigrid-project/hedgehog)](https://github.com/unigrid-project/hedgehog/graphs/commit-activity)
[![Last commit](https://img.shields.io/github/last-commit/unigrid-project/hedgehog)](https://github.com/unigrid-project/hedgehog/commits/master)

<img align="right" width="300px" height="auto" src="documentation/hedgehog-logo.png" alt="Hedgehog">

Hedgehog is a high-performance, concurrent peer-to-peer treechain (blockchain) network built on top of [Netty](https://netty.io/) and QUIC. One executable is the network daemon, the command-line client that controls it and a stand-alone key utility.

__What works today:__
- Peer-to-peer distribution over QUIC
- Gridnode sporks: network parameters that one board key signs and a second co-signs before they take effect, so the mints they hold can be viewed on any node
- REST interface
- A signed snapshot of the legacy chain: every address, balance and transaction

__In development or planned:__
- Network storage: files encrypted, erasure coded and spread over the gridnodes, which repair lost fragments themselves
- An S3-compatible endpoint over network storage, for the AWS SDKs, rclone, restic and other S3 clients
- Built in SOCKS5 proxy through shard groups of gridnodes
- Access to network storage through [Janus](https://github.com/unigrid-project/janus-java) and virtual desktop drives
- WebAssembly support, compute and GPU workloads
- Duality consensus
- Replacing the network and consensus chain of the [legacy daemon](https://github.com/unigrid-project/daemon)

<p align="center">
  <img width="600px" src="https://raw.githubusercontent.com/unigrid-project/hedgehog/badges/loc-history.svg" alt="Lines of today's code by the month they were written, and the total">
</p>

## Documentation
How the board makes a mint is described in [Minting](documentation/minting.md).

The [wiki](https://github.com/unigrid-project/hedgehog/wiki) gives a short overview of each part:

- [Architecture overview](https://github.com/unigrid-project/hedgehog/wiki/Architecture-overview)
- [Peer-to-peer network protocol](https://github.com/unigrid-project/hedgehog/wiki/Peer-to-peer-network-protocol)
- [Grid sporks](https://github.com/unigrid-project/hedgehog/wiki/Grid-sporks)
- [REST interface](https://github.com/unigrid-project/hedgehog/wiki/REST-interface)
- [Network storage](https://github.com/unigrid-project/hedgehog/wiki/Network-storage) and [Erasure coding](https://github.com/unigrid-project/hedgehog/wiki/Erasure-coding)
- [S3 endpoint](https://github.com/unigrid-project/hedgehog/wiki/S3-endpoint)
- [SOCKS proxy](https://github.com/unigrid-project/hedgehog/wiki/SOCKS-proxy)
- [Build, testing and native image](https://github.com/unigrid-project/hedgehog/wiki/Build-testing-and-native-image)

## Building and running
Hedgehog requires Java 25+ and [Maven](https://maven.apache.org/). From the Hedgehog directory:

> mvn clean install

This creates `application/target/hedgehog-<version>-jar-with-dependencies.jar`. Start it with `java -jar`, and pass `--help` to see the commands and options of this release. Depending on the options, Hedgehog acts as a network daemon, a client or a stand-alone application.

The native executable wraps a JVM and the Hedgehog jar. Build it with `mvn package` inside `native-image`, with `GRAALVM_HOME` pointing at a GraalVM 25 installation. The result is `native-image/target/hedgehog.bin`, or `hedgehog.exe` on Windows.

## Releases
Every release on the [releases page](https://github.com/unigrid-project/hedgehog/releases) carries the executables for Linux, macOS on Apple Silicon and Windows, the runnable jar, and the signed chain snapshot `bootstrap.dat.gz` that `hedgehog bootstrap fetch` downloads. Intel Macs run the jar.

### Running on Windows
The Windows executable is built with the Microsoft Visual C++ toolchain and needs the Visual C++ runtime DLLs (`VCRUNTIME140.dll`, `VCRUNTIME140_1.dll` and `MSVCP140.dll`). A fresh Windows installation does not always have them, and the executable then fails to start with a "The code execution cannot proceed because VCRUNTIME140.dll was not found" dialog. To install them and start Hedgehog:

1. Download `vc_redist.x64.exe` from Microsoft: [aka.ms/vs/17/release/vc_redist.x64.exe](https://aka.ms/vs/17/release/vc_redist.x64.exe).
2. Run it, accept the licence terms and click Install. Approve the administrator prompt. Choose Repair if it says the runtime is already installed.
3. Restart the computer if the installer asks for it.
4. Download `hedgehog-<version>-win64.exe` and its `.asc` signature from the [releases page](https://github.com/unigrid-project/hedgehog/releases) into one folder, and verify it as described above.
5. Open PowerShell or Command Prompt in that folder and run `.\hedgehog-<version>-win64.exe --help`.
6. When Windows SmartScreen warns about an unknown publisher, choose More info, then Run anyway.
7. Allow the executable through Windows Defender Firewall when it asks, so that other nodes can reach it.

The runnable jar needs no extra DLLs, only Java 25+: `java -jar hedgehog-<version>-jar-with-dependencies.jar --help`.

Every asset has a detached signature (`.asc`) made with the Unigrid Foundation release key, [release-key.asc](release-key.asc), fingerprint

> A1CB 0037 B3B9 2D59 5FA1 536C 95A9 8E88 8B0B A5D9

To verify all downloads at once, from the directory that holds them:

> gpg --import release-key.asc
>
> gpg --verify SHA256SUMS.asc SHA256SUMS
>
> sha256sum -c SHA256SUMS

### Cutting a release
Releases are cut from a clean `master` with `release.sh`, which needs `gh` logged in and the secret half of the release key:

1. `./release.sh cut` builds and tests the project, tags `vX.Y.Z`, opens the next snapshot version and pushes. The tag builds the executables and drafts the release.
2. Prepare the snapshot with `bootstrap import` and `bootstrap sign`, as described in [Legacy chain snapshot](https://github.com/unigrid-project/hedgehog/wiki/Legacy-chain-snapshot).
3. `./release.sh publish --bootstrap bootstrap.dat --codename "<Name>"` signs every asset, attaches the snapshot and a signed `SHA256SUMS`, and publishes. Without `--bootstrap` the previous release's snapshot is carried forward.

`./release.sh --help` lists the remaining options.
