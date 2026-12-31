package com.tuachotu.controller

import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.server.Route
import akka.http.scaladsl.model._
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try
import spray.json._
import ch.megard.akka.http.cors.scaladsl.settings.CorsSettings
import ch.megard.akka.http.cors.scaladsl.model.HttpOriginMatcher
import akka.http.scaladsl.model.headers.HttpOrigin
import ch.megard.akka.http.cors.scaladsl.CorsDirectives._


class UserController(private val access: AccountAccess)(implicit ec: ExecutionContext) {
  def this()(implicit ec: ExecutionContext) = this(AccountAccess.live)
  import access.{authenticated, created, denied, describe, duplicate, invalid, json, lookup, missing, resolve, users, uuid}
  import AccountAccess.Actor

  val corsSettings: CorsSettings = CorsSettings.defaultSettings
    .withAllowedOrigins(
      HttpOriginMatcher(
        HttpOrigin("http://localhost:3000"),
        HttpOrigin("https://home-owners.tech")
      )
    )
    .withAllowCredentials(true)

  private def listUsers(actor: Actor, query: Seq[(String, String)]): Future[HttpResponse] = {
    val q = query.toMap
    val page = q.getOrElse("page", "1").toIntOption.filter(_ > 0)
    val limit = q.getOrElse("limit", "25").toIntOption.filter(n => n > 0 && n <= 100)
    val role = q.get("role")
    if (!actor.admin) Future.successful(denied)
    else if (q.size != query.size || !q.keySet.subsetOf(Set("page", "limit", "role")) ||
        role.exists(r => !r.matches("[A-Za-z0-9_-]{1,64}")) || page.isEmpty || limit.isEmpty)
      Future.successful(invalid)
    else users.page(role, limit.get, (page.get - 1L) * limit.get)
      .map { rows =>
        val results = rows.map { case (user, roles) => describe(Actor(user, roles)) }
        json(StatusCodes.OK, JsArray(results.toVector))
      }
  }

  private def register(actor: Actor, body: String): Future[HttpResponse] = {
    if (!actor.admin) return Future.successful(denied)
    Try(body.parseJson.asJsObject.fields).toOption.flatMap { fields =>
      fields.get("firebaseUid").collect {
        case JsString(uid) if fields.size == 1 && uid.trim.nonEmpty && uid.length <= 128 && !uid.contains(0.toChar) => uid
      }
    } match {
      case None => Future.successful(invalid)
      case Some(uid) => users.findByFirebaseId(uid).flatMap {
        case Some(_) => Future.successful(duplicate)
        case None => lookup(uid).flatMap {
          case None => Future.successful(missing)
          case Some(profile) => users.register(uid, profile, actor.user.id.toString).map {
            case None => duplicate
            case Some(user) => created(s"/api/users/${user.id}", describe(Actor(user, Seq("HO"))))
          }
        }
      }
    }
  }

  def routes: Route = cors(corsSettings) {
    path("api" / "users" / "login") {
      get {
        authenticated(onMissingUser = access.error(StatusCodes.Forbidden, "User is not registered.")) { actor =>
          Future.successful(json(StatusCodes.OK, describe(actor)))
        }
      }
    } ~
    path("api" / "users") {
      parameterSeq { query =>
        get { authenticated()(a => listUsers(a, query)) } ~
        post { entity(as[String]) { body =>
          authenticated()(a => if (query.nonEmpty) Future.successful(invalid) else register(a, body))
        }}
      }
    } ~
    path("api" / "users" / Segment) { raw =>
      get { parameterSeq { query =>
        authenticated() { actor =>
          uuid(raw).filter(_ => query.isEmpty) match {
            case None => Future.successful(invalid)
            case Some(id) if !actor.permits(id) => Future.successful(denied)
            case Some(id) => users.userById(id).flatMap {
              case None => Future.successful(missing)
              case Some(user) => resolve(user).map(a => json(StatusCodes.OK, describe(a)))
            }
          }
        }
      }}
    }
  }
}
