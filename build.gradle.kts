import java.util.jar.JarOutputStream
import java.util.jar.Manifest

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.1.20" apply false
    id("org.jetbrains.compose") version "1.8.0" apply false
    id("com.android.application") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.20" apply false
    id("com.google.devtools.ksp") version "2.1.20-1.0.32" apply false
}

// Windows JDK reads @argfiles in the system code page. Use ASCII file URIs
// in a manifest so a UTF-8 project directory works even on legacy locales.
subprojects {
    if (System.getProperty("os.name").startsWith("Windows") && projectDir.path.any { it.code > 127 }) {
        tasks.withType<Test>().configureEach {
            doFirst {
                val pathJar = File(System.getProperty("java.io.tmpdir"), "ledger-${projectDir.path.hashCode()}-$name.jar")
                val manifest = Manifest()
                manifest.mainAttributes.putValue("Manifest-Version", "1.0")
                manifest.mainAttributes.putValue("Class-Path", classpath.files.joinToString(" ") {
                    it.toURI().toASCIIString()
                })
                JarOutputStream(pathJar.outputStream(), manifest).close()
                classpath = files(pathJar)
            }
        }
    }
}
