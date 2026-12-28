package org.galaxio.avro

import io.confluent.kafka.schemaregistry.client.{SchemaMetadata, SchemaRegistryClient}
import org.mockito.Mockito.{doThrow, times, verify, when}
import org.mockito.MockitoSugar
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.IOException
import java.util.Collections
import java.util.concurrent.{ConcurrentLinkedQueue, CyclicBarrier, TimeUnit}
import scala.jdk.CollectionConverters._
import scala.util.Try

class RegistryClientsSpec extends AnyFlatSpec with Matchers with MockitoSugar {

  /** Creates mock clients on demand and remembers them. */
  private final class Factory {
    private val made                        = new ConcurrentLinkedQueue[SchemaRegistryClient]()
    def create(): SchemaRegistryClient      = {
      val client = mock[SchemaRegistryClient]
      made.add(client)
      client
    }
    def created: List[SchemaRegistryClient] = made.asScala.toList
  }

  /** Runs `count` pinned reads that all hold their client until every one of them has one. */
  private def simultaneousReads(clients: RegistryClients, count: Int): List[SchemaRegistryClient] = {
    val everyoneHasOne = new CyclicBarrier(count)
    BoundedParallel.traverse((1 to count).toList, count) { _ =>
      clients.pinned { client =>
        everyoneHasOne.await(5, TimeUnit.SECONDS)
        client
      }
    }
  }

  "RegistryClients.pinned" should "give simultaneous reads a client each" in {
    val factory = new Factory
    val clients = RegistryClients.growing(mock[SchemaRegistryClient])(() => factory.create())

    simultaneousReads(clients, 3).toSet should have size 3
  }

  it should "use one client for reads that follow each other" in {
    val factory = new Factory
    val primary = mock[SchemaRegistryClient]
    val clients = RegistryClients.growing(primary)(() => factory.create())

    List.fill(3)(clients.pinned(identity)).toSet shouldBe Set(primary)
    factory.created shouldBe Nil
  }

  it should "take a client back after a failed read" in {
    val factory = new Factory
    val clients = RegistryClients.growing(mock[SchemaRegistryClient])(() => factory.create())

    (1 to 3).foreach(_ => Try(clients.pinned(_ => throw new IOException("reset"))).isFailure shouldBe true)
    factory.created shouldBe Nil
  }

  "RegistryClients.latest" should "read through the primary client while the others are in use" in {
    val factory = new Factory
    val primary = mock[SchemaRegistryClient]
    val newest  = new SchemaMetadata(1, 7, "AVRO", Collections.emptyList(), "\"string\"")
    when(primary.getLatestSchemaMetadata("order-value")).thenReturn(newest)
    val clients = RegistryClients.growing(primary)(() => factory.create())

    clients.pinned(_ => clients.latest("order-value")) shouldBe newest
    factory.created shouldBe Nil
  }

  "RegistryClients.close" should "close every client it created, also after one fails to close, and leave the primary open" in {
    val factory = new Factory
    val primary = mock[SchemaRegistryClient]
    val clients = RegistryClients.growing(primary)(() => factory.create())
    simultaneousReads(clients, 3)
    factory.created should have size 2
    factory.created.foreach(client => doThrow(new IOException("busy")).when(client).close())

    clients.close()

    factory.created.foreach(client => verify(client).close())
    verify(primary, times(0)).close()
  }

  "RegistryClients.single" should "serve simultaneous reads with the one client it was given" in {
    val client = mock[SchemaRegistryClient]

    simultaneousReads(RegistryClients.single(client), 3).toSet shouldBe Set(client)
  }
}
