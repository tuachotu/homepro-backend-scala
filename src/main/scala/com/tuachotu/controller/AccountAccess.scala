package com.tuachotu.controller

import akka.http.scaladsl.model._
import akka.http.scaladsl.model.headers.Location
import akka.http.scaladsl.server.{Route, Directives}
import com.tuachotu.model.db.User
import com.tuachotu.model.response.{UserLoginResponse, UserLoginResponseProtocol}
import com.tuachotu.repository._
import com.tuachotu.service._
import com.tuachotu.util.{FirebaseAuthHandler, InvalidInputException}
import spray.json._
import java.util.UUID
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

private[tuachotu] object AccountAccess {
  case class Actor(user: User, roles: Seq[String]) {
    def admin: Boolean = roles.contains("AD")
    def permits(owner: UUID): Boolean = user.id == owner || admin
  }

  def live(implicit ec: ExecutionContext): AccountAccess =
    new AccountAccess(new UserService(new UserRepository()),
      new UserRoleService(new UserRoleRepository(), new RoleRepository()),
      token => FirebaseAuthHandler.validateTokenAsync(token).map(_.toOption),
      uid => FirebaseAuthHandler.lookup(uid), new HomeRepository())
}

private[tuachotu] class AccountAccess(
    val users: UserService, roles: UserRoleService,
    validate: String => Future[Option[Map[String, Any]]],
    val lookup: String => Future[Option[Map[String, Any]]],
    inventory: HomeRepository
)(implicit ec: ExecutionContext) extends Directives {
  import AccountAccess.Actor
  import UserLoginResponseProtocol._

  def json(status: StatusCode, body: JsValue): HttpResponse =
    HttpResponse(status, entity = HttpEntity(ContentTypes.`application/json`, body.compactPrint))
  def created(path: String, body: JsValue): HttpResponse =
    json(StatusCodes.Created, body).addHeader(Location(Uri(path)))
  def error(status: StatusCode, message: String): HttpResponse =
    json(status, JsObject("error" -> JsString(message)))
  val denied = error(StatusCodes.Forbidden, "Forbidden")
  val missing = error(StatusCodes.NotFound, "User not found")
  val invalid = error(StatusCodes.BadRequest, "Invalid request")
  val duplicate = error(StatusCodes.Conflict, "Account already registered")
  private val unauthorized = error(StatusCodes.Unauthorized, "Invalid or missing bearer token")
  def uuid(s: String): Option[UUID] =
    Try(UUID.fromString(s)).toOption.filter(_.toString.equalsIgnoreCase(s))

  def describe(actor: Actor): JsValue =
    UserLoginResponse(actor.user.id.toString, actor.user.name.getOrElse("NoName"),
      actor.roles.mkString(", ")).toJson

  def resolve(user: User): Future[Actor] =
    roles.getRoleNamesByUserId(user.id).map(Actor(user, _))

  def authenticated(onMissingUser: HttpResponse = denied)(run: Actor => Future[HttpResponse]): Route =
    optionalHeaderValueByName("Authorization") {
      case Some(header) if header.startsWith("Bearer ") && header.drop(7).trim.nonEmpty =>
        val result = validate(header.drop(7)).flatMap { claims =>
          claims.flatMap(_.get("user_id")).collect { case id: String if id.nonEmpty => id } match {
            case None => Future.successful(unauthorized)
            case Some(uid) =>
              users.findByFirebaseId(uid).flatMap {
                case Some(user) if user.deletedAt.isEmpty => resolve(user).flatMap(run)
                case _ => Future.successful(onMissingUser)
              }
          }
        }
        complete(result.recover {
          case _: InvalidInputException => error(StatusCodes.BadRequest, "Invalid Firebase profile")
          case scala.util.control.NonFatal(_) => error(StatusCodes.InternalServerError, "Request failed")
        })
      case _ => complete(unauthorized)
    }

  // Only for GET/POST inventory and photos. Mutations of existing resources
  // continue to use the original membership checks.
  def forInventory(actor: Actor, id: UUID, item: Boolean)(member: => Future[Boolean])
      (run: => Future[HttpResponse]): Future[HttpResponse] = {
    val allowed = if (actor.admin) inventory.inventoryTargetExists(id, item) else member
    allowed.flatMap {
      case true => run
      case false if actor.admin => Future.successful(error(StatusCodes.NotFound, "Target not found"))
      case false => Future.successful(denied)
    }
  }

  def forOwner(actor: Actor, id: UUID)(run: => Future[HttpResponse]): Future[HttpResponse] =
    if (!actor.permits(id)) Future.successful(denied)
    else if (actor.user.id == id) run
    else users.userById(id).flatMap {
      case None => Future.successful(missing)
      case Some(user) => resolve(user).flatMap { target =>
        if (target.roles.contains("HO")) run else Future.successful(denied)
      }
    }
}
