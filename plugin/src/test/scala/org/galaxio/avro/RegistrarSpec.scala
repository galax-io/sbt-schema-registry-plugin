package org.galaxio.avro

import io.confluent.kafka.schemaregistry.ParsedSchema
import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient
import io.confluent.kafka.schemaregistry.client.rest.entities.{Schema, SchemaReference => ConfluentReference}
import org.apache.avro.{Schema => AvroRecord}
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.{any, anyBoolean, eq => eqTo}
import org.mockito.Mockito.{verify, verifyNoMoreInteractions, when}
import org.mockito.MockitoSugar
import org.scalatest.EitherValues._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.File
import scala.jdk.CollectionConverters._

class RegistrarSpec extends AnyFlatSpec with Matchers with MockitoSugar {

  private def tempFileWith(content: String, suffix: String = ".avsc"): File = {
    val f = File.createTempFile("schema-", suffix)
    f.deleteOnExit()
    java.nio.file.Files.write(f.toPath, content.getBytes("UTF-8"))
    f
  }

  "Registrar.readSchemaFile" should "read content from existing file" in {
    val f   = tempFileWith("""{"type":"string"}""")
    val reg = RegistryRegistration("test-subject", f)

    Registrar.readSchemaFile(reg) shouldBe Right("""{"type":"string"}""")
  }

  it should "return FileNotFound for missing file" in {
    val reg = RegistryRegistration("test-subject", new File("/nonexistent/path.avsc"))

    Registrar.readSchemaFile(reg) shouldBe Left(RegistryError.FileNotFound(new File("/nonexistent/path.avsc")))
  }

  "Registrar.registerAll" should "register all schemas successfully" in {
    val client = mock[SchemaRegistryClient]
    val f1     = tempFileWith("""{"type":"string"}""")
    val f2     = tempFileWith("""{"type":"int"}""")

    when(client.register(eqTo("sub1"), any[ParsedSchema]())).thenReturn(1)
    when(client.register(eqTo("sub2"), any[ParsedSchema]())).thenReturn(2)

    val regs = List(
      RegistryRegistration("sub1", f1),
      RegistryRegistration("sub2", f2),
    )

    val results = Registrar.registerAll(client, regs)
    results should have size 2
    results(0) shouldBe Right(RegisteredSchema("sub1", 1))
    results(1) shouldBe Right(RegisteredSchema("sub2", 2))
  }

  it should "return errors for failed registrations without stopping" in {
    val client = mock[SchemaRegistryClient]
    val f1     = tempFileWith("""{"type":"string"}""")
    val f2     = new File("/does/not/exist.avsc")

    when(client.register(eqTo("sub1"), any[ParsedSchema]())).thenReturn(1)

    val regs = List(
      RegistryRegistration("sub1", f1),
      RegistryRegistration("sub2", f2),
    )

    val results = Registrar.registerAll(client, regs)
    results should have size 2
    results(0) shouldBe Right(RegisteredSchema("sub1", 1))
    results(1) shouldBe a[Left[_, _]]
    results(1).left.value shouldBe RegistryError.FileNotFound(f2)
  }

  it should "handle empty registration list" in {
    val client  = mock[SchemaRegistryClient]
    val results = Registrar.registerAll(client, List.empty)
    results shouldBe empty
  }

  it should "return RegistrationFailed when client throws" in {
    val client = mock[SchemaRegistryClient]
    val f      = tempFileWith("""{"type":"string"}""")

    when(client.register(eqTo("fail-sub"), any[ParsedSchema]()))
      .thenThrow(new RuntimeException("Connection refused"))

    val results = Registrar.registerAll(client, List(RegistryRegistration("fail-sub", f)))
    results should have size 1
    results.head shouldBe a[Left[_, _]]
    results.head.left.value shouldBe a[RegistryError.RegistrationFailed]
    results.head.left.value.message should include("fail-sub")
    results.head.left.value.message should include("Connection refused")
  }

  "Registrar.partitionResults" should "separate errors and successes" in {
    val results: List[Either[String, Int]] = List(Right(1), Left("e1"), Right(2), Left("e2"))
    val (errors, successes)                = Registrar.partitionResults(results)
    errors shouldBe List("e1", "e2")
    successes shouldBe List(1, 2)
  }

  it should "handle all successes" in {
    val results: List[Either[String, Int]] = List(Right(1), Right(2))
    val (errors, successes)                = Registrar.partitionResults(results)
    errors shouldBe empty
    successes shouldBe List(1, 2)
  }

  it should "handle all errors" in {
    val results: List[Either[String, Int]] = List(Left("e1"), Left("e2"))
    val (errors, successes)                = Registrar.partitionResults(results)
    errors shouldBe List("e1", "e2")
    successes shouldBe empty
  }

  "Registrar.buildParsedSchema" should "build Avro schema from valid content" in {
    val result = Registrar.buildParsedSchema("test", """{"type":"string"}""", SchemaType.Avro)
    result shouldBe a[Right[_, _]]
    result.value.schemaType() shouldBe "AVRO"
  }

  it should "return RegistrationFailed for invalid Avro content" in {
    val result = Registrar.buildParsedSchema("test", "not valid avro", SchemaType.Avro)
    result shouldBe a[Left[_, _]]
    result.left.value shouldBe a[RegistryError.RegistrationFailed]
  }

  it should "return RegistrationFailed for Protobuf when provider not on classpath" in {
    val result = Registrar.buildParsedSchema("test", "syntax = \"proto3\";", SchemaType.Protobuf)
    result shouldBe a[Left[_, _]]
    result.left.value shouldBe a[RegistryError.RegistrationFailed]
    result.left.value.message should include("Schema provider not on classpath")
  }

  it should "return RegistrationFailed for Json when provider not on classpath" in {
    val result = Registrar.buildParsedSchema("test", """{"type":"object"}""", SchemaType.Json)
    result shouldBe a[Left[_, _]]
    result.left.value shouldBe a[RegistryError.RegistrationFailed]
    result.left.value.message should include("Schema provider not on classpath")
  }

  it should "build Avro schema with references" in {
    val refs   = List(SchemaReference("Base", "base-subject", 1))
    val result = Registrar.buildParsedSchema("test", """{"type":"string"}""", SchemaType.Avro, refs)
    result shouldBe a[Right[_, _]]
    result.value.references() should have size 1
  }

  it should "be extension-agnostic — schema type is determined by the SchemaType parameter, not the file" in {
    val result = Registrar.buildParsedSchema("test", """{"type":"string"}""", SchemaType.Avro)
    result shouldBe a[Right[_, _]]
    result.value.schemaType() shouldBe "AVRO"
  }

  it should "include dependency name in error for missing Protobuf provider" in {
    val result = Registrar.buildParsedSchema("test", "syntax = \"proto3\";", SchemaType.Protobuf)
    result shouldBe a[Left[_, _]]
    result.left.value.message should include("kafka-protobuf-provider")
  }

  it should "include dependency name in error for missing JSON provider" in {
    val result = Registrar.buildParsedSchema("test", """{"type":"object"}""", SchemaType.Json)
    result shouldBe a[Left[_, _]]
    result.left.value.message should include("kafka-json-schema-provider")
  }

  "Registrar.registerAll" should "pass references from RegistryRegistration to client" in {
    val client = mock[SchemaRegistryClient]
    val f      = tempFileWith("""{"type":"string"}""")
    val refs   = List(SchemaReference("Base", "base-subject", 1))

    when(client.register(eqTo("ref-sub"), any[ParsedSchema]())).thenReturn(1)

    val regs    = List(RegistryRegistration("ref-sub", f, SchemaType.Avro, refs))
    val results = Registrar.registerAll(client, regs)
    results should have size 1
    results.head shouldBe Right(RegisteredSchema("ref-sub", 1))
  }

  it should "not read a reference that an Avro schema declares but does not need" in {
    val client        = mock[SchemaRegistryClient]
    val looseDefault  = """{"type":"record","name":"Loose","fields":[{"name":"n","type":"int","default":"none"}]}"""
    val registrations = List(
      RegistryRegistration("loose", tempFileWith(looseDefault), SchemaType.Avro, List(SchemaReference("Base", "base", 1))),
    )
    when(client.register(eqTo("loose"), any[ParsedSchema]())).thenReturn(7)

    Registrar.registerAll(client, registrations) shouldBe List(Right(RegisteredSchema("loose", 7)))
    verify(client).register(eqTo("loose"), any[ParsedSchema]())
    verifyNoMoreInteractions(client)
  }

  private def recordWith(name: String, field: String): String =
    s"""{"type":"record","name":"$name","namespace":"org.galaxio","fields":[$field]}"""

  private def nested(typeName: String): String = s"""{"name":"nested","type":"org.galaxio.$typeName"}"""

  private def stored(subject: String, body: String, references: ConfluentReference*): Schema =
    new Schema(subject, 1, 1, "AVRO", references.asJava, body)

  it should "register an Avro schema with the types of its direct and indirect references" in {
    val client     = mock[SchemaRegistryClient]
    val registered = ArgumentCaptor.forClass(classOf[ParsedSchema])
    val leaf       = stored("leaf", recordWith("Leaf", """{"name":"id","type":"long"}"""))
    val middle     =
      stored("middle", recordWith("Middle", nested("Leaf")), new ConfluentReference("org.galaxio.Leaf", "leaf", 1))
    when(client.getByVersion(eqTo("leaf"), eqTo(1), anyBoolean())).thenReturn(leaf)
    when(client.getByVersion(eqTo("middle"), eqTo(1), anyBoolean())).thenReturn(middle)
    when(client.register(eqTo("top"), any[ParsedSchema]())).thenReturn(5)

    val top = RegistryRegistration(
      "top",
      tempFileWith(recordWith("Top", nested("Middle"))),
      SchemaType.Avro,
      List(SchemaReference("org.galaxio.Middle", "middle", 1)),
    )

    Registrar.registerAll(client, List(top)) shouldBe List(Right(RegisteredSchema("top", 5)))
    verify(client).register(eqTo("top"), registered.capture())
    registered.getValue.references.asScala.map(_.getSubject).toList shouldBe List("middle")
    registered.getValue.rawSchema.asInstanceOf[AvroRecord].getField("nested").schema.getFullName shouldBe "org.galaxio.Middle"
  }

  it should "name the referenced schema it cannot read" in {
    val client = mock[SchemaRegistryClient]
    when(client.getByVersion(eqTo("gone"), eqTo(3), anyBoolean())).thenThrow(new RuntimeException("Subject not found"))

    val top = RegistryRegistration(
      "top",
      tempFileWith(recordWith("Top", nested("Gone"))),
      SchemaType.Avro,
      List(SchemaReference("org.galaxio.Gone", "gone", 3)),
    )

    Registrar.registerAll(client, List(top)).head.left.value.message shouldBe
      "Failed to register top: cannot read referenced schema gone version 3: Subject not found"
  }
}
