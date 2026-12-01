package com.wangzan101.mika.core.testutil

/**
 * 这些用例依赖符号链接 / Linux 文件模式 / PRoot rootfs,Windows 上跑不了;
 * 在 Windows 上整体跳过,而不是让它们红着(HONOR 真机做验收)。
 */
fun skipOnWindows() {
    org.junit.Assume.assumeFalse(
        "Windows 没有符号链接权限 / Linux 文件模式",
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true),
    )
}
