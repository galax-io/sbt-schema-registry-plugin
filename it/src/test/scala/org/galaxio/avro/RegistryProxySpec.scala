package org.galaxio.avro

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.util.concurrent.CompletableFuture

/** The proxy must be able to show concurrency, or a peak of one would prove nothing about the plugin. */
class RegistryProxySpec extends AnyFlatSpec with Matchers with SchemaRegistryContainerSuite {

  private def getAll(url: String, count: Int): List[Int] = {
    val client  = HttpClient.newHttpClient()
    val request = HttpRequest.newBuilder(URI.create(s"$url/subjects")).build()
    val answers = List.fill(count)(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()))
    CompletableFuture.allOf(answers: _*).join()
    answers.map(_.join().statusCode())
  }

  "RegistryProxy" should "see simultaneous requests as simultaneous and forward all of them" in {
    val proxy = RegistryProxy.gated(registryUrl, 4)(_ => true)
    try {
      getAll(proxy.url, 4) shouldBe List.fill(4)(200)
      proxy.gateFilled shouldBe true
      proxy.peak shouldBe 4
      proxy.requests shouldBe List.fill(4)("/subjects")
    } finally proxy.close()
  }

  it should "report the requests above the size of its gate" in {
    val proxy = RegistryProxy.gated(registryUrl, 4)(_ => true)
    try {
      getAll(proxy.url, 6)
      proxy.peak shouldBe 6
    } finally proxy.close()
  }

  it should "say that its gate was not filled when the requests come one by one" in {
    val proxy = RegistryProxy.gated(registryUrl, 2)(_ => true)
    try {
      (1 to 2).foreach(_ => getAll(proxy.url, 1))
      proxy.gateFilled shouldBe false
      proxy.peak shouldBe 1
    } finally proxy.close()
  }
}
