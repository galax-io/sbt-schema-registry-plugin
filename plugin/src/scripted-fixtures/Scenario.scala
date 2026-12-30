import java.io.File
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** A schema another one refers to, by the name it uses for it. */
final case class Ref(name: String, subject: String, version: Int = 1)

/** The registry of a scenario: its subjects carry a prefix of their own, so scenarios and reruns do not meet. */
object Scenario {

  val registry: String = sys.env.getOrElse("SCHEMA_REGISTRY_URL", "http://localhost:8081")
  private val client   = HttpClient.newHttpClient()

  val prefix: String = UUID.randomUUID().toString.take(8)

  lazy val proxy: RegistryProxy = new RegistryProxy(registry)
  lazy val spare: RegistryProxy = new RegistryProxy(registry)

  def subject(name: String): String = s"$prefix-$name"

  def register(subject: String, schemaType: String, schema: String, references: Ref*): Unit = {
    val refs     = references
      .map(ref => s"""{"name":${quoted(ref.name)},"subject":${quoted(ref.subject)},"version":${ref.version}}""")
      .mkString("[", ",", "]")
    val request  = HttpRequest
      .newBuilder(URI.create(s"$registry/subjects/${segment(subject)}/versions"))
      .header("Content-Type", "application/vnd.schemaregistry.v1+json")
      .POST(HttpRequest.BodyPublishers.ofString(s"""{"schemaType":"$schemaType","schema":${quoted(schema)},"references":$refs}"""))
      .build()
    val response = client.send(request, HttpResponse.BodyHandlers.ofString())
    require(response.statusCode == 200, s"registering $subject failed: ${response.statusCode} ${response.body}")
  }

  /** An Avro record of the namespace `it` with one field for every named type it uses, or one string field. */
  def record(name: String, uses: String*): String = {
    val fields =
      if (uses.isEmpty) Seq("""{"name":"value","type":"string"}""")
      else uses.map(used => s"""{"name":"field$used","type":"it.$used"}""")
    s"""{"type":"record","name":"$name","namespace":"it","fields":${fields.mkString("[", ",", "]")}}"""
  }

  def schemaRequests: Int = schemaRequests(proxy)

  def schemaRequests(asked: RegistryProxy): Int = asked.requests.count(_.matches("/subjects/[^/]+/versions/[^/]+"))

  def listRequests: Int = proxy.requests.count(_ == "/subjects")

  /** The schema files of a folder, without the plugin's own file. */
  def files(folder: File): Seq[String] = Option(folder.list()).toSeq.flatten.filterNot(_.startsWith(".")).sorted

  def expect[A](what: String, actual: A, expected: A): Unit =
    require(actual == expected, s"$what: expected $expected, got $actual")

  private def segment(text: String): String = URLEncoder.encode(text, UTF_8).replace("+", "%20")

  private def quoted(text: String): String =
    text.flatMap {
      case '"'  => "\\\""
      case '\\' => "\\\\"
      case '\n' => "\\n"
      case char => char.toString
    }.mkString("\"", "", "\"")
}
