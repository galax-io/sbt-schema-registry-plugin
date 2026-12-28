package org.galaxio.avro

import io.confluent.kafka.schemaregistry.avro.AvroSchema
import io.confluent.kafka.schemaregistry.client.{SchemaRegistryClient, SchemaVersionFetcher}
import io.confluent.kafka.schemaregistry.client.rest.{entities => confluent}
import io.confluent.kafka.schemaregistry.{AbstractSchemaProvider, ParsedSchema}

import java.nio.file.Files
import java.util.{Collections, ArrayList => JArrayList}
import scala.util.Try

object Registrar {

  def readSchemaFile(reg: RegistryRegistration): Either[RegistryError, String] =
    if (!reg.file.exists()) Left(RegistryError.FileNotFound(reg.file))
    else
      Try(new String(Files.readAllBytes(reg.file.toPath), "UTF-8")).toEither.left
        .map(RegistryError.FileReadFailed(reg.file, _))

  def buildParsedSchema(
      subject: String,
      content: String,
      schemaType: SchemaType,
      references: List[SchemaReference] = Nil,
  ): Either[RegistryError, ParsedSchema] = {
    val cRefs = toConfluentRefs(references)
    schemaType match {
      case SchemaType.Avro     =>
        Try {
          if (cRefs.isEmpty) new AvroSchema(content): ParsedSchema
          // AvroSchema(String, List[SchemaReference], Map[String,String], SchemaMetadata) — last param nullable
          else new AvroSchema(content, cRefs, Collections.emptyMap[String, String](), null): ParsedSchema
        }.toEither.left.map(RegistryError.RegistrationFailed(subject, _))
      case SchemaType.Protobuf =>
        loadSchema(
          subject,
          "io.confluent.kafka.schemaregistry.protobuf.ProtobufSchema",
          content,
          cRefs,
          "kafka-protobuf-provider",
        )
      case SchemaType.Json     =>
        loadSchema(subject, "io.confluent.kafka.schemaregistry.json.JsonSchema", content, cRefs, "kafka-json-schema-provider")
    }
  }

  /** Parses the schema of a registration. An Avro schema that uses a type from another schema cannot be parsed alone: then the
    * schemas it refers to, directly and through each other, are read from the registry and the schema is parsed with them.
    * Schemas that parse without them cost no request.
    */
  private[avro] def parse(
      client: SchemaRegistryClient,
      registration: RegistryRegistration,
      content: String,
  ): Either[RegistryError, ParsedSchema] =
    buildParsedSchema(registration.subject, content, registration.schemaType, registration.references) match {
      case Left(_) if registration.schemaType == SchemaType.Avro && registration.references.nonEmpty =>
        parseWithReferences(client, registration, content)
      case parsed                                                                                    => parsed
    }

  private def parseWithReferences(
      client: SchemaRegistryClient,
      registration: RegistryRegistration,
      content: String,
  ): Either[RegistryError, ParsedSchema] =
    Try {
      val references = toConfluentRefs(registration.references)
      val bodies     =
        AbstractSchemaProvider.resolveReferences(new ReferencedSchemas(client), registration.subject, references, false, false)
      new AvroSchema(content, references, bodies, null): ParsedSchema
    }.toEither.left.map(RegistryError.RegistrationFailed(registration.subject, _))

  /** Reads referenced schemas for Confluent's resolver and says which one could not be read. */
  private final class ReferencedSchemas(client: SchemaRegistryClient) extends SchemaVersionFetcher {

    override def tenant(): String = client.tenant()

    override def getByVersion(subject: String, version: Int, lookupDeletedSchema: Boolean): confluent.Schema =
      Try(client.getByVersion(subject, version, lookupDeletedSchema)).fold(
        error =>
          throw new IllegalStateException(
            s"cannot read referenced schema $subject version $version: ${error.getMessage}",
            error,
          ),
        identity,
      )
  }

  private def toConfluentRefs(
      refs: List[SchemaReference],
  ): java.util.List[confluent.SchemaReference] = {
    val list = new JArrayList[confluent.SchemaReference](refs.size)
    refs.foreach(r => list.add(new confluent.SchemaReference(r.name, r.subject, r.version)))
    list
  }

  private def loadSchema(
      subject: String,
      className: String,
      content: String,
      cRefs: java.util.List[confluent.SchemaReference] = Collections.emptyList(),
      depArtifact: String = "",
  ): Either[RegistryError, ParsedSchema] =
    Try {
      val clazz = Class.forName(className)
      if (cRefs.isEmpty) {
        clazz.getConstructor(classOf[String]).newInstance(content).asInstanceOf[ParsedSchema]
      } else {
        // ProtobufSchema and JsonSchema share a (String, List, Map, ...) constructor shape.
        // We match on (String, List, Map) prefix and pass nulls only for reference-type trailing params.
        val ctor = clazz.getConstructors.find { c =>
          val p = c.getParameterTypes
          p.length >= 3 &&
          p(0) == classOf[String] &&
          classOf[java.util.List[_]].isAssignableFrom(p(1)) &&
          classOf[java.util.Map[_, _]].isAssignableFrom(p(2)) &&
          p.drop(3).forall(!_.isPrimitive)
        }
          .getOrElse(sys.error(s"No references constructor found for $className"))
        val args = new Array[Object](ctor.getParameterTypes.length)
        args(0) = content
        args(1) = cRefs
        args(2) = Collections.emptyMap[String, String]()
        ctor.newInstance(args: _*).asInstanceOf[ParsedSchema]
      }
    }.toEither.left.map {
      case e: ClassNotFoundException =>
        val hint =
          if (depArtifact.nonEmpty) s"Add '$depArtifact' dependency" else "Add the appropriate Confluent provider dependency"
        RegistryError.RegistrationFailed(
          subject,
          new RuntimeException(s"Schema provider not on classpath ($className). $hint.", e),
        )
      case e                         =>
        RegistryError.RegistrationFailed(subject, e)
    }

  def registerAll(
      client: SchemaRegistryClient,
      registrations: List[RegistryRegistration],
  ): List[Either[RegistryError, RegisteredSchema]] =
    registrations.map { reg =>
      for {
        content  <- readSchemaFile(reg)
        parsed   <- parse(client, reg, content)
        schemaId <- Try(client.register(reg.subject, parsed)).toEither.left
                      .map(RegistryError.RegistrationFailed(reg.subject, _))
      } yield RegisteredSchema(reg.subject, schemaId)
    }

  def partitionResults[E, A](results: List[Either[E, A]]): (List[E], List[A]) = {
    val errors    = results.collect { case Left(e) => e }
    val successes = results.collect { case Right(a) => a }
    (errors, successes)
  }
}
