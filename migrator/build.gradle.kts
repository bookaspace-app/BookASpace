plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(project(":api"))
    runtimeOnly(libs.mysql.connector)
    runtimeOnly(libs.logback.classic)
}

application {
    mainClass.set("app.bookaspace.fbs.migrator.MainKt")
}
