plugins {
    id("java")
    id("com.gradleup.shadow")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.20.1-R0.1-SNAPSHOT")
    implementation(files("libs/axs-api.jar"))
    compileOnly(files("libs/ArcartX-2.10.100.jar", "libs/Vault.jar"))
    compileOnly("me.clip:placeholderapi:2.11.6")
    implementation("com.zaxxer:HikariCP:5.1.0")
    compileOnly("redis.clients:jedis:5.2.0")
    implementation("com.google.code.gson:gson:2.11.0")
    runtimeOnly("org.xerial:sqlite-jdbc:3.46.0.0")
    runtimeOnly("com.mysql:mysql-connector-j:8.4.0")
    compileOnly("com.sk89q.worldedit:worldedit-bukkit:7.2.15")
    implementation("com.github.Querz:NBT:6.1")
    testCompileOnly("io.papermc.paper:paper-api:1.20.1-R0.1-SNAPSHOT")
    testCompileOnly(files("libs/axs-api.jar"))
    testRuntimeOnly("io.papermc.paper:paper-api:1.20.1-R0.1-SNAPSHOT")
    testRuntimeOnly(files("libs/axs-api.jar"))
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("com.github.seeseemelk:MockBukkit-v1.20:3.32.1")
    testImplementation(project(":aubade-game-skyblock"))
    testImplementation("org.xerial:sqlite-jdbc:3.45.3.0")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation("com.zaxxer:HikariCP:5.1.0")
    runtimeOnly(project(":aubade-game-skyblock"))
}

tasks.shadowJar {
    archiveBaseName.set("Aubade")
    archiveClassifier.set("")
    archiveVersion.set(project.version.toString())
    configurations = listOf(project.configurations.getByName("runtimeClasspath"))
    relocate("net.querz", "xuanmo.aubade.libs.nbt")
    relocate("xuanmo.arcartxsuite.api", "xuanmo.aubade.internal.api")
    relocate("com.zaxxer.hikari", "xuanmo.aubade.internal.hikari")
    relocate("com.google.gson", "xuanmo.aubade.internal.gson")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
}

tasks.processResources {
    inputs.property("version", project.version)
    filesMatching("plugin.yml") { expand("version" to project.version) }
}

tasks.jar {
    enabled = false
}

tasks.build {
    dependsOn(tasks.shadowJar)
}

val apiJar by tasks.registering(Jar::class) {
    archiveBaseName.set("Aubade")
    archiveClassifier.set("api")
    dependsOn(tasks.classes)
    from(sourceSets.main.get().output)
    include("xuanmo/aubade/api/**")
}

tasks.build {
    dependsOn(apiJar)
}
