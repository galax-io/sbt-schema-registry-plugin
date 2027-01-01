package org.galaxio.schemaregistry

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*

/** One request the registry got. */
enum RegistryCall {
  case Version(subject: String, version: Int)
  case Latest(subject: String)
  case Subjects
  case Register(subject: String, draft: Draft)
  case Find(subject: String, draft: Draft)
  case Check(subject: String, draft: Draft)
  case Versions(subject: String, deleted: Boolean)
  case Level(subject: Option[String])
  case SetLevel(subject: Option[String], level: CompatibilityLevel)
  case Delete(subject: String, version: Option[Int], permanent: Boolean)
}

/** How a write goes wrong. */
enum WriteFault {
  case LostAnswer
  case Fails(error: RegistryError)
}

/** A registry that holds its schemas in memory, records every request and fails the ones it is told to. `writeFaults` are taken
  * one per write of a subject; without `namesVersion` a write is answered with no version, as before registry 8. `incompatible`
  * are the reasons a check of a subject answers with.
  */
final class InMemoryRegistry(
    schemas: Seq[Schema],
    failures: Map[RegistryCall, RegistryError] = Map.empty,
    writeFaults: Map[String, Seq[WriteFault]] = Map.empty,
    namesVersion: Boolean = true,
    incompatible: Map[String, Seq[String]] = Map.empty,
    levels: Map[String, String] = Map.empty,
    softDeleted: Set[(String, Int)] = Set.empty,
) extends PublishingRegistry, AdministeredRegistry {
  private val recorded = new ConcurrentLinkedQueue[RegistryCall]
  private val stored   = new AtomicReference(schemas.toVector)
  private val faults   = new AtomicReference(writeFaults)
  private val held     = new AtomicReference(levels.map { case (subject, level) => Option(subject) -> level })

  private val softened = new AtomicReference(softDeleted)

  def calls: Seq[RegistryCall] = recorded.asScala.toSeq

  private def answer[A](call: RegistryCall, value: => Option[A]): Either[RegistryError, A] = {
    recorded.add(call)
    failures.get(call).toLeft(value).flatMap(_.toRight(RegistryError.Permanent(s"not found: $call")))
  }

  def version(subject: String, version: Int): Either[RegistryError, Schema] =
    answer(RegistryCall.Version(subject, version), stored.get.find(s => s.subject == subject && s.version == version))

  def latest(subject: String): Either[RegistryError, Schema] =
    answer(RegistryCall.Latest(subject), stored.get.filter(_.subject == subject).maxByOption(_.version))

  def subjects(): Either[RegistryError, Seq[String]] =
    answer(RegistryCall.Subjects, Some(stored.get.map(_.subject).distinct.sorted))

  def register(subject: String, draft: Draft): Either[RegistryError, Registered] = {
    recorded.add(RegistryCall.Register(subject, draft))
    nextFault(subject) match {
      case Some(WriteFault.Fails(error)) => Left(error)
      case Some(WriteFault.LostAnswer)   =>
        store(subject, draft)
        Left(RegistryError.Transient("the answer is lost"))
      case None                          =>
        val written = store(subject, draft)
        Right(Registered(written.id, Option.when(namesVersion)(written.version)))
    }
  }

  def find(subject: String, draft: Draft): Either[RegistryError, Found] = {
    val call = RegistryCall.Find(subject, draft)
    recorded.add(call)
    failures.get(call).toLeft(lookUp(subject, draft))
  }

  def check(subject: String, draft: Draft): Either[RegistryError, Seq[String]] = {
    val call = RegistryCall.Check(subject, draft)
    recorded.add(call)
    failures.get(call).toLeft(incompatible.getOrElse(subject, Seq.empty))
  }

  def versions(subject: String, deleted: Boolean): Either[RegistryError, Seq[Int]] =
    answer(RegistryCall.Versions(subject, deleted), Some(numbers(subject).filter(deleted || !soft(subject, _))))

  def delete(subject: String, version: Option[Int], permanent: Boolean): Either[RegistryError, Deleted] = {
    val call    = RegistryCall.Delete(subject, version, permanent)
    recorded.add(call)
    val targets = numbers(subject).filter(number => version.forall(_ == number))
    val live    = targets.filterNot(soft(subject, _))
    val missing = RegistryError.Permanent(s"not found: $call")

    def remove(): Deleted =
      if (permanent) {
        stored.updateAndGet(_.filterNot(schema => schema.subject == subject && targets.contains(schema.version)))
        Deleted.Versions(targets)
      } else {
        softened.updateAndGet(_ ++ live.map(subject -> _))
        Deleted.Versions(live)
      }

    failures.get(call).toLeft(()).flatMap { _ =>
      def answered: Either[RegistryError, Deleted] =
        if (targets.isEmpty) Left(missing)
        else if (permanent && live.nonEmpty) Right(Deleted.StillLive("it is not soft-deleted"))
        else if (!permanent && live.isEmpty) Right(Deleted.SoftAlready("it is soft-deleted"))
        else Right(remove())

      nextFault(subject) match {
        case Some(WriteFault.Fails(error)) => Left(error)
        case Some(WriteFault.LostAnswer)   => answered.flatMap(_ => Left(RegistryError.Transient("the answer is lost")))
        case None                          => answered
      }
    }
  }

  def level(subject: Option[String]): Either[RegistryError, Option[String]] =
    answer(RegistryCall.Level(subject), Some(held.get.get(subject)))

  def setLevel(subject: Option[String], level: CompatibilityLevel): Either[RegistryError, Unit] = {
    val call = RegistryCall.SetLevel(subject, level)
    recorded.add(call)

    def write(): Unit = {
      held.updateAndGet(_.updated(subject, level.written))
      ()
    }

    failures.get(call).toLeft(()).flatMap { _ =>
      nextFault(subject.getOrElse("")) match {
        case Some(WriteFault.Fails(error)) => Left(error)
        case Some(WriteFault.LostAnswer)   =>
          write()
          Left(RegistryError.Transient("the answer is lost"))
        case None                          => Right(write())
      }
    }
  }

  private def numbers(subject: String): Seq[Int] = stored.get.filter(_.subject == subject).map(_.version)

  private def soft(subject: String, version: Int): Boolean = softened.get.contains(subject -> version)

  private def nextFault(subject: String): Option[WriteFault] =
    faults
      .getAndUpdate(left => left.updated(subject, left.getOrElse(subject, Seq.empty).drop(1)))
      .getOrElse(subject, Seq.empty)
      .headOption

  def close(): Unit = ()

  private def lookUp(subject: String, draft: Draft): Found = {
    val references = draft.references.map(to => SubjectVersion(to.subject, to.version))
    val versions   = stored.get.filter(_.subject == subject)
    versions
      .find(held => held.kind == draft.kind && held.body == draft.body && held.referred == references)
      .fold(if (versions.isEmpty) Found.NoSubject else Found.Unregistered)(held => Found.Version(idOf(held), held.version))
  }

  private def store(subject: String, draft: Draft): Found.Version =
    lookUp(subject, draft) match {
      case found: Found.Version => found
      case _                    =>
        val next  = stored.get.filter(_.subject == subject).map(_.version).maxOption.getOrElse(0) + 1
        val added = Schema(subject, next, draft.kind, draft.body, draft.references)
        stored.updateAndGet(_ :+ added)
        Found.Version(idOf(added), next)
    }

  private def idOf(schema: Schema): Int = stored.get.indexOf(schema) + 1
}
