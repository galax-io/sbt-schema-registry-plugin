package org.galaxio.schemaregistry
package confluent

import io.confluent.kafka.schemaregistry.SchemaProvider
import io.confluent.kafka.schemaregistry.client.rest.entities.Schema as RestSchema
import io.confluent.kafka.schemaregistry.client.{CachedSchemaRegistryClient, SchemaVersionFetcher}

import java.util.Properties
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** Parses a schema with the provider of its format that Confluent publishes. The provider of Avro comes with the client; the
  * two others are added by the build that wants them.
  */
final class ConfluentParser(load: String => Option[Class[?]]) extends SchemaParser {

  private final case class Format(provider: String, artifact: String)

  private def format(kind: SchemaKind): Format = {
    val root = "io.confluent.kafka.schemaregistry"
    kind match {
      case SchemaKind.Avro     => Format(s"$root.avro.AvroSchemaProvider", "kafka-schema-registry-client")
      case SchemaKind.Protobuf => Format(s"$root.protobuf.ProtobufSchemaProvider", "kafka-protobuf-provider")
      case SchemaKind.Json     => Format(s"$root.json.JsonSchemaProvider", "kafka-json-schema-provider")
    }
  }

  def parse(schema: Schema, referred: Map[SubjectVersion, Schema]): Either[String, Unit] = {
    val wanted = format(schema.kind)

    load(wanted.provider) match {
      case None           =>
        Left(
          s"there is no parser of ${schema.kind.extension} schemas: add " +
            s"""libraryDependencies += "io.confluent" % "${wanted.artifact}" % "${ConfluentParser.version}" to project/plugins.sbt""",
        )
      case Some(provider) =>
        Try {
          val parser = provider.asSubclass(classOf[SchemaProvider]).getDeclaredConstructor().newInstance()
          parser.configure(Map(SchemaProvider.SCHEMA_VERSION_FETCHER_CONFIG -> fetcher(referred)).asJava)
          parser.parseSchemaOrElseThrow(rest(schema), true, false).validate(false)
        }.toEither.left.map(reason)
    }
  }

  /** What the parser says and what lies at the bottom of it: the first alone is often only "Invalid JSON". */
  private def reason(failure: Throwable): String = {
    val causes   = Iterator.iterate(Option(failure))(_.flatMap(at => Option(at.getCause))).takeWhile(_.isDefined).flatten
    val messages = causes.take(8).map(at => Option(at.getMessage).getOrElse(at.getClass.getSimpleName)).toSeq

    (messages.take(1) ++ messages.takeRight(1)).distinct.mkString(": ")
  }

  private def fetcher(referred: Map[SubjectVersion, Schema]): SchemaVersionFetcher =
    new SchemaVersionFetcher {
      def tenant(): String = "default"

      def getByVersion(subject: String, version: Int, lookupDeleted: Boolean): RestSchema =
        referred.get(SubjectVersion(subject, version)).map(rest).orNull
    }

  private def rest(schema: Schema): RestSchema =
    new RestSchema(
      schema.subject,
      Integer.valueOf(schema.version),
      Integer.valueOf(-1),
      ConfluentRegistry.typeName(schema.kind),
      schema.references.map(ConfluentRegistry.reference).asJava,
      schema.body,
    )
}

object ConfluentParser {

  def apply(): ConfluentParser = new ConfluentParser(name => Try(Class.forName(name)).toOption)

  /** The version of the Confluent client the plugin is built with, which its parsers must match. */
  private lazy val version: String = {
    val written = "/META-INF/maven/io.confluent/kafka-schema-registry-client/pom.properties"
    Option(classOf[CachedSchemaRegistryClient].getResourceAsStream(written)).flatMap { stream =>
      Using.resource(stream) { open =>
        val properties = new Properties()
        properties.load(open)
        Option(properties.getProperty("version"))
      }
    }
      .getOrElse("the version of the Confluent client")
  }
}
