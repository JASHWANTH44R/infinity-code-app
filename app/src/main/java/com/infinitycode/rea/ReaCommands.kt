package com.infinitycode.rea

/** Pinned Node LTS and the exact guest commands the Android installer runs. */

data class PinnedNodeRelease(
    val version: String,
    val assetName: String,
    val sha256: String,
    val url: String,
)

object ReaNodeRelease {
    /**
     * Node 26.15.0 "Lithium" LTS satisfies rea-agents 7.1.0 engines
     * (^22.23.4 || ^24.22.1 || >=26.12.1). SHA-256 from nodejs.org SHASUMS256.txt.
     */
    val pinned = PinnedNodeRelease(
        version = "26.15.0",
        assetName = "node-v26.15.0-linux-arm64.tar.xz",
        sha256 = "9e5b85bcf94d014fa1790a3215f9d72974ad5832fa9f9b9459fa01d415fd30af",
        url = "https://nodejs.org/dist/v26.15.0/node-v26.15.0-linux-arm64.tar.xz",
    )

    /** Official Node builds are glibc; there is no official aarch64 musl build. */
    fun select(cpu: DeviceCpu, libc: DeviceLibc): PinnedNodeRelease? =
        if (cpu == DeviceCpu.AARCH64 && libc == DeviceLibc.GNU) pinned else null
}

object ReaPaths {
    const val NODE_DIR = "/opt/infinity-node"
    const val REA_DIR = "/opt/infinity-rea"
    const val CRAFT_DIR = "/opt/infinity-craft"
    const val ANALYSIS_DIR = "/opt/infinity-analysis"

    const val NODE_BIN = "$NODE_DIR/bin"
    const val REA_NPM_PREFIX = "$REA_DIR/npm"
    const val REA_BIN = "$REA_NPM_PREFIX/bin/rea"
    const val CRAFT_BIN = "/usr/local/bin/craft-anything-cli"
    const val REA_WRAPPER = "/usr/local/bin/rea"
}

object ReaCommands {

    fun extractNode(archiveName: String): String = buildString {
        append("set -e; mkdir -p ${ReaPaths.NODE_DIR}; ")
        append("tar -xJf ${ReaPaths.NODE_DIR}/$archiveName -C ${ReaPaths.NODE_DIR} --strip-components=1; ")
        append("chmod +x ${ReaPaths.NODE_BIN}/node ${ReaPaths.NODE_BIN}/npm; ")
        append("${ReaPaths.NODE_BIN}/node --version")
    }

    fun npmInstallRea(version: String): String = buildString {
        append("set -e; export PATH=${ReaPaths.NODE_BIN}:\$PATH; ")
        append("npm install -g --prefix ${ReaPaths.REA_NPM_PREFIX} rea-agents@$version --ignore-scripts; ")
        append("mkdir -p /usr/local/bin; ")
        // Wrapper so `rea mcp` works from any shell (OpenCode does not inherit our PATH).
        append("printf '%s\\n' '#!/bin/sh' 'export PATH=${ReaPaths.NODE_BIN}:\$PATH' ")
        append("'exec ${ReaPaths.REA_BIN} \"\$@\"' > ${ReaPaths.REA_WRAPPER}; ")
        append("chmod +x ${ReaPaths.REA_WRAPPER}; ")
        append("rea --version")
    }

    fun reaDoctor(): String = "rea doctor --json"
    fun reaMcpSmoke(): String =
        "printf '%s\\n' '{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},\"clientInfo\":{\"name\":\"probe\",\"version\":\"1\"}}}' " +
            "| timeout 25 rea mcp | head -c 400"

    fun installAptPackages(packages: List<String>): String =
        "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y --no-install-recommends ${packages.joinToString(" ")}"

    fun installApkPackages(packages: List<String>): String =
        "/sbin/apk add --no-cache ${packages.joinToString(" ")}"

    fun installPipPackage(packageSpec: String): String =
        "python3 -m pip install --break-system-packages $packageSpec"

    fun extractCraft(archiveName: String): String = buildString {
        append("set -e; mkdir -p ${ReaPaths.CRAFT_DIR}; ")
        append("tar -xzf ${ReaPaths.CRAFT_DIR}/$archiveName -C ${ReaPaths.CRAFT_DIR}; ")
        append("BIN=\$(find ${ReaPaths.CRAFT_DIR} -type f -name 'craft-anything-cli' | head -n 1); ")
        append("test -n \"\$BIN\"; chmod +x \"\$BIN\"; mkdir -p /usr/local/bin; ")
        append("ln -sf \"\$BIN\" ${ReaPaths.CRAFT_BIN}; ")
        append("craft-anything-cli --version")
    }

    fun craftDoctor(): String = "craft-anything-cli doctor"
    fun craftCommands(): String = "craft-anything-cli commands"
    fun craftMcpHelp(): String = "craft-anything-cli mcp --help 2>&1"
    fun craftCommandsHelp(): String = "craft-anything-cli commands --help 2>&1"

    fun uninstallRea(): String =
        "rm -rf ${ReaPaths.REA_DIR} ${ReaPaths.NODE_DIR} ${ReaPaths.REA_WRAPPER}"

    fun uninstallCraft(): String = "rm -rf ${ReaPaths.CRAFT_DIR} ${ReaPaths.CRAFT_BIN}"

    fun uninstallAll(): String = "${uninstallRea()}; ${uninstallCraft()}"

    /** Paths that uninstall may delete. /opt/infinity-analysis must never appear here. */
    fun uninstallPaths(): List<String> = listOf(
        ReaPaths.REA_DIR,
        ReaPaths.NODE_DIR,
        ReaPaths.REA_WRAPPER,
        ReaPaths.CRAFT_DIR,
        ReaPaths.CRAFT_BIN,
    )
}