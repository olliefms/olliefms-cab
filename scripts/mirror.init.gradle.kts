// Takes libraries from Google's mirror of Maven Central, which turns busy addresses away (429 Too Many Requests),
// GitHub's runners among them. An init script, so that it covers the SDK's own build too.
// Usage: ./gradlew -I scripts/mirror.init.gradle.kts ...
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"

fun RepositoryHandler.useMirror() = all {
    if (this is MavenArtifactRepository && url.host in setOf("repo1.maven.org", "repo.maven.apache.org")) setUrl(mirror)
}

beforeSettings {
    pluginManagement.repositories.useMirror()
    @Suppress("UnstableApiUsage")
    dependencyResolutionManagement.repositories.useMirror()
}
