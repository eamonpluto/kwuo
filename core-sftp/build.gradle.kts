plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    // Apache-2.0 SSH/SFTP client with Ed25519, ECDSA, RSA, and streaming SFTP.
    implementation("com.hierynomus:sshj:0.39.0")
    // Full BouncyCastle provider replacing Android's stripped system "BC" provider for SSHJ.
    api("org.bouncycastle:bcprov-jdk18on:1.79")
    implementation("org.slf4j:slf4j-nop:2.0.13")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
