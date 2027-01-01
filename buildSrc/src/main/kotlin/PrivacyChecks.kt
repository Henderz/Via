import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import javax.xml.parsers.DocumentBuilderFactory

/** Fails if the merged manifest requests or declares a permission that isn't in [allowed]. See CLAUDE.md. */
abstract class CheckPermissions : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val allowed: SetProperty<String>

    @TaskAction
    fun check() {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(mergedManifest.get().asFile)
        val tags = listOf("uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m",
            "permission", "permission-group", "permission-tree")
        val found = tags.flatMap { tag ->
            val nodes = document.getElementsByTagName(tag)
            (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("android:name").nodeValue }
        }.toSet()
        val unexpected = found - allowed.get()
        if (unexpected.isNotEmpty()) {
            throw GradleException("The merged manifest has permissions that are not allowed: $unexpected. "
                + "If a dependency adds them, build/outputs/logs/manifest-merger-*-report.txt shows which one.")
        }
    }
}

/** Requests and replies must never end up in a log, so shipped code must not log at all. See CLAUDE.md. */
abstract class CheckNoLogging : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @TaskAction
    fun check() {
        val logging = Regex("""android\.util\.Log|\bLog\.[a-z]+\(|\bprintln\(|\bprint\(|printStackTrace|System\.(out|err)|java\.util\.logging|Timber""")
        val hits = sources.files.sorted().flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line -> if (logging.containsMatchIn(line)) "${file.path}:${i + 1}" else null }
        }
        if (hits.isNotEmpty()) throw GradleException("Logging is not allowed in this project:\n" + hits.joinToString("\n"))
    }
}
