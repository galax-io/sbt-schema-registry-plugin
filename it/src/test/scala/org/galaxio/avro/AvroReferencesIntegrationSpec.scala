package org.galaxio.avro

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.File
import java.nio.file.Files
import scala.util.Using

/** Avro schemas that use a type defined in another schema, registered and checked on a real registry. */
class AvroReferencesIntegrationSpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  private def schemaFile(name: String, fields: String*): File = {
    val file = File.createTempFile("avro-ref-it-", ".avsc")
    file.deleteOnExit()
    val body = s"""{"type":"record","name":"$name","namespace":"org.galaxio","fields":[${fields.mkString(",")}]}"""
    Files.write(file.toPath, body.getBytes("UTF-8"))
    file
  }

  private val idField = """{"name":"id","type":"long"}"""

  private def fieldOf(typeName: String): String = s"""{"name":"nested","type":"org.galaxio.$typeName"}"""

  private def reference(typeName: String, subject: String): SchemaReference =
    SchemaReference(s"org.galaxio.$typeName", subject, 1)

  private def dependent(subject: String, file: File, references: SchemaReference*): RegistryRegistration =
    RegistryRegistration(subject, file, SchemaType.Avro, references.toList)

  private def register(registrations: RegistryRegistration*): List[Either[RegistryError, RegisteredSchema]] =
    Registrar.registerAll(registryClient, registrations.toList)

  private def storedReferences(subject: String): List[(String, String, Int)] = {
    val stored = registryClient.getLatestSchemaMetadata(subject).getReferences
    (0 until stored.size).toList.map(stored.get).map(r => (r.getName, r.getSubject, r.getVersion.intValue))
  }

  "schemaRegistryRegister" should "register a schema that uses a type registered before it in the same run" in {
    val results = register(
      RegistryRegistration("it-avro-base", schemaFile("Base", idField)),
      dependent("it-avro-dependent", schemaFile("Dependent", fieldOf("Base")), reference("Base", "it-avro-base")),
    )

    results.collect { case Right(schema) => schema.subject } shouldBe List("it-avro-base", "it-avro-dependent")
    storedReferences("it-avro-dependent") shouldBe List(("org.galaxio.Base", "it-avro-base", 1))
  }

  it should "register a schema that uses a type the registry already has" in {
    register(RegistryRegistration("it-avro-known", schemaFile("Known", idField))).forall(_.isRight) shouldBe true

    val results =
      register(dependent("it-avro-late", schemaFile("Late", fieldOf("Known")), reference("Known", "it-avro-known")))
    results.collect { case Right(schema) => schema.subject } shouldBe List("it-avro-late")
  }

  it should "register a chain whose schemas declare only their direct references" in {
    val results = register(
      RegistryRegistration("it-avro-c", schemaFile("C", idField)),
      dependent("it-avro-b", schemaFile("B", fieldOf("C")), reference("C", "it-avro-c")),
      dependent("it-avro-a", schemaFile("A", fieldOf("B")), reference("B", "it-avro-b")),
    )

    results.collect { case Right(schema) => schema.subject } shouldBe List("it-avro-c", "it-avro-b", "it-avro-a")
    storedReferences("it-avro-a") shouldBe List(("org.galaxio.B", "it-avro-b", 1))
  }

  it should "name the direct reference it cannot read" in {
    val results =
      register(dependent("it-avro-orphan", schemaFile("Orphan", fieldOf("Gone")), reference("Gone", "it-avro-gone")))

    results.head.left.map(_.message).left.getOrElse("") should include("cannot read referenced schema it-avro-gone version 1")
  }

  it should "name the reference it cannot read behind another one" in {
    register(
      RegistryRegistration("it-avro-hidden", schemaFile("Hidden", idField)),
      dependent("it-avro-middle", schemaFile("Middle", idField), reference("Hidden", "it-avro-hidden")),
    ).forall(_.isRight) shouldBe true
    val top = dependent("it-avro-top", schemaFile("Top", fieldOf("Middle")), reference("Middle", "it-avro-middle"))

    Using.resource(RegistryProxy(registryUrl, RegistryProxy.Fault.always(404)(_.contains("/it-avro-hidden/")))) { proxy =>
      Using.resource(Downloader.buildClient(proxy.url)) { client =>
        val result = Registrar.registerAll(client, List(top)).head
        result.left.map(_.message).left.getOrElse("") should include("cannot read referenced schema it-avro-hidden version 1")
      }
    }
  }

  "schemaRegistryTestCompatibility" should "judge a schema that uses a type from another schema" in {
    val base       = reference("Checked", "it-avro-checked")
    val withNested = fieldOf("Checked")
    register(
      RegistryRegistration("it-avro-checked", schemaFile("Checked", idField)),
      dependent("it-avro-judged", schemaFile("Judged", withNested), base),
    ).forall(_.isRight) shouldBe true

    def check(added: String): CompatibilityResult =
      CompatibilityChecker.checkOne(
        registryClient,
        dependent("it-avro-judged", schemaFile("Judged", withNested, added), base),
      )

    check("""{"name":"note","type":"string","default":""}""") shouldBe CompatibilityResult.Compatible("it-avro-judged")
    check("""{"name":"note","type":"string"}""") should matchPattern {
      case CompatibilityResult.Incompatible("it-avro-judged", messages) if messages.nonEmpty =>
    }
  }
}
