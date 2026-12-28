// 16 KB 页尺寸门禁。
//
// targetSdk 36 起，Android 要求带原生库的应用按 16 KB 页对齐；4 KB 对齐的 .so 在
// 16 KB 设备上要么弹兼容模式对话框、要么直接加载失败。这里直接解析 ELF 程序头，
// 不依赖 readelf / objdump（Windows 构建机也能跑），把回归挡在构建流程里。
//
// 校验对象是「合并后的原生库目录」而不是 src/main/jniLibs：
// - 预编译库路线（-PusePrebuiltNative）与全量 NDK 路线最终都会经过 merge*NativeLibs，
//   只盯 jniLibs 会在换成 NDK 构建 / 换 flavor 时静默失效；
// - 因此本任务挂在 merge{Debug,Release}NativeLibs 之后（finalizedBy），
//   扫不到任何 .so 时判定失败，而不是「跳过即通过」。

val verifyNativePageAlignment = tasks.register("verifyNativePageAlignment") {
    group = "verification"
    description = "校验合并后的原生库 PT_LOAD 是否按 16 KB 页对齐"

    doLast {
        val roots = listOf(
            project.layout.buildDirectory.dir("intermediates/merged_native_libs").get().asFile,
            project.layout.projectDirectory.dir("src/main/jniLibs").asFile,
        ).filter { it.exists() }

        val soFiles = roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".so") }
                .toList()
        }.distinct()

        if (soFiles.isEmpty()) {
            throw GradleException(
                "verifyNativePageAlignment: 没有找到任何 .so，无法确认 16 KB 对齐。" +
                    "若本次构建确实不带原生库，请用 -PskipPageAlignmentCheck 显式跳过。"
            )
        }

        // 依赖 AAR 里会带 32 位库（lib/x86、lib/armeabi-v7a 等），16 KB 页要求只对
        // 64 位（arm64-v8a / x86_64）生效，非 64 位直接跳过并计数，不参与判定。
        var checked = 0
        var skipped = 0
        val problems = mutableListOf<String>()
        soFiles.forEach { file ->
            if (!is64BitElf(file)) {
                skipped++
                return@forEach
            }
            checked++
            checkElfAlignment(file)?.let { problems += it }
        }
        if (checked == 0) {
            throw GradleException(
                "verifyNativePageAlignment: 找到 ${soFiles.size} 个 .so，但没有一个是 64 位 ELF，" +
                    "无法确认 16 KB 对齐。若本次构建确实不带 64 位原生库，请用 -PskipPageAlignmentCheck 显式跳过。"
            )
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "16 KB 页对齐校验失败，这些原生库在 16 KB 设备上会加载失败：\n" +
                    problems.joinToString("\n")
            )
        }
        logger.lifecycle(
            "verifyNativePageAlignment: $checked 个 64 位原生库均为 16 KB 对齐" +
                if (skipped > 0) "（跳过 $skipped 个 32 位库）" else ""
        )
    }
}

/** 是否为 64 位小端 ELF（本机/交叉编译产物都满足）。 */
fun is64BitElf(file: java.io.File): Boolean {
    java.io.RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 20L) return false
        val ident = ByteArray(6)
        raf.readFully(ident)
        return ident[0] == 0x7F.toByte() && ident[1] == 'E'.code.toByte() &&
            ident[2] == 'L'.code.toByte() && ident[3] == 'F'.code.toByte() &&
            ident[4].toInt() == 2 && ident[5].toInt() == 1
    }
}

/**
 * 只读 ELF 头与程序头表，不把整个 .so（6 MB+）读进堆。
 *
 * @return 问题描述；对齐合法时返回 null
 */
fun checkElfAlignment(file: java.io.File): String? {
    java.io.RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 64L) return "${file.name}: 文件过短，不是 ELF"
        val ident = ByteArray(16)
        raf.readFully(ident)
        if (ident[0] != 0x7F.toByte() || ident[1] != 'E'.code.toByte() ||
            ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()
        ) {
            return "${file.name}: 不是 ELF 文件"
        }
        if (ident[4].toInt() != 2) return "${file.name}: 不是 64 位 ELF，无法自动校验"
        if (ident[5].toInt() != 1) return "${file.name}: 不是小端 ELF，无法自动校验"

        val header = ByteArray(64)
        raf.seek(0)
        raf.readFully(header)
        val buf = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val phOff = buf.getLong(0x20)
        val phEntSize = buf.getShort(0x36).toInt() and 0xFFFF
        val phNum = buf.getShort(0x38).toInt() and 0xFFFF
        if (phEntSize <= 0x30) return "${file.name}: 程序头尺寸异常"

        val entry = ByteArray(phEntSize)
        for (i in 0 until phNum) {
            raf.seek(phOff + i.toLong() * phEntSize)
            if (raf.read(entry) < phEntSize) break
            val ph = java.nio.ByteBuffer.wrap(entry).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            if (ph.getInt(0) != 1) continue // 只看 PT_LOAD
            val align = ph.getLong(0x30)
            if (align < 0x4000L) {
                return "${file.name}: PT_LOAD p_align=0x${align.toString(16)}（需 >= 0x4000）"
            }
        }
    }
    return null
}

// 合并原生库之后立刻校验：这时 build/intermediates/merged_native_libs 已就绪，
// 预编译库与 NDK 产物两条路线都能覆盖到。
listOf("mergeDebugNativeLibs", "mergeReleaseNativeLibs").forEach { taskName ->
    tasks.matching { it.name == taskName }.configureEach {
        if (!project.hasProperty("skipPageAlignmentCheck")) {
            finalizedBy(verifyNativePageAlignment)
        }
    }
}
