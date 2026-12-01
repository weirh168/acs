package com.wangzan101.mika.core.workspace

import java.io.File
import java.nio.file.Files

class WorkspaceFileGateTest : WorkspaceFileGateContract() {
    @org.junit.Before fun onlyOnUnix() = com.wangzan101.mika.core.testutil.skipOnWindows()
    override val sys: FdSys = NioFdSys
    override fun tempDir(): File = Files.createTempDirectory("gate").toFile()
}
