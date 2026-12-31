package com.tuachotu.controller

import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.server.Route
import akka.http.scaladsl.model._
import akka.http.scaladsl.model.StatusCodes
import com.tuachotu.service.{HomeService, HomeItemService, UserService, S3Service}
import com.tuachotu.repository.{HomeRepository, HomeItemRepository, UserRepository}
import com.tuachotu.model.request.{AddHomeRequest, AddHomeRequestJsonProtocol}
import com.tuachotu.model.response.{HomeResponseProtocol, AddHomeResponseProtocol}
import com.tuachotu.util.{FirebaseAuthHandler, LoggerUtil, UnauthorizedAccessException, UserNotFoundException}
import com.tuachotu.util.LoggerUtil.Logger
import spray.json._
import ch.megard.akka.http.cors.scaladsl.CorsDirectives._
import ch.megard.akka.http.cors.scaladsl.settings.CorsSettings
import ch.megard.akka.http.cors.scaladsl.model.HttpOriginMatcher
import akka.http.scaladsl.model.headers.HttpOrigin

import java.util.UUID
import scala.concurrent.{ExecutionContext, Future}
import scala.util.{Failure, Success, Try}

class HomeController(private val access: AccountAccess, homeService: HomeService)(implicit ec: ExecutionContext) {
  def this()(implicit ec: ExecutionContext) = this(AccountAccess.live, new HomeService(new HomeRepository()))
  implicit private val logger: Logger = LoggerUtil.getLogger(getClass)
  
  private val homeItemRepository = new HomeItemRepository()
  private val userRepository = new UserRepository()
  private lazy val s3Service = new S3Service()
  
  private lazy val homeItemService = new HomeItemService(homeItemRepository, s3Service)
  private val userService = new UserService(userRepository)

  import HomeResponseProtocol._
  import AddHomeRequestJsonProtocol._
  import AddHomeResponseProtocol._

  // Define CORS settings with allowed origins
  val corsSettings: CorsSettings = CorsSettings.defaultSettings
    .withAllowedOrigins(
      HttpOriginMatcher(
        HttpOrigin("http://localhost:3000"),
        HttpOrigin("https://home-owners.tech")
      )
    )
    .withAllowCredentials(true)

  private def parseHome(body: String, actor: UUID): Option[(UUID, AddHomeRequest)] =
    Try {
      val fields = body.parseJson.asJsObject.fields
      require(fields.keySet.subsetOf(Set("name", "address", "metadata", "userId")))
      val owner = fields.get("userId") match {
        case None => actor
        case Some(JsString(value)) => access.uuid(value).getOrElse(deserializationError("Invalid userId"))
        case _ => deserializationError("Invalid userId")
      }
      val request = JsObject(fields - "userId").convertTo[AddHomeRequest]
      require(request.name.trim.nonEmpty)
      owner -> request
    }.toOption

  def homesRoute: Route = cors(corsSettings) {
    path("api" / "homes") {
      parameterSeq { query =>
        get {
          access.authenticated() { actor =>
            query match {
              case Seq(("userId", raw)) => access.uuid(raw) match {
                case None => Future.successful(access.invalid)
                case Some(owner) => access.forOwner(actor, owner) {
                  homeService.getHomesByUserId(owner).map(rows => access.json(StatusCodes.OK, rows.toJson))
                }
              }
              case _ => Future.successful(access.invalid)
            }
          }
        } ~
        post { entity(as[String]) { body =>
          access.authenticated() { actor =>
            parseHome(body, actor.user.id).filter(_ => query.isEmpty) match {
              case None => Future.successful(access.invalid)
              case Some((owner, request)) => access.forOwner(actor, owner) {
                homeService.createHome(request, owner, actor.user.id).map {
                  case None => access.error(StatusCodes.Conflict, "User already has a home")
                  case Some(home) => access.created(s"/api/homes/${home.id}", home.toJson)
                }
              }
            }
          }
        }}
      }
    }
  }

  def homeItemsRoute: Route = cors(corsSettings) {
    path("api" / "homes" / JavaUUID / "items") { homeId =>
      get {
        optionalHeaderValueByName("Authorization") {
          case Some(authHeader) if authHeader.startsWith("Bearer ") =>
            val token = authHeader.substring(7)
            parameters(
              "type".optional,
              "emergency".as[Boolean].optional,
              "limit".as[Int] ? 50,
              "offset".as[Int] ? 0
            ) { (itemType, emergency, limit, offset) =>
              
              // Log incoming request
              logger.info("GET /api/homes/{homeId}/items request received",
                "homeId", homeId.toString,
                "type", itemType.getOrElse("not_provided"),
                "emergency", emergency.getOrElse("not_provided").toString,
                "limit", limit,
                "offset", offset,
                "hasAuthToken", "true")
              
              val result = for {
                // Validate Firebase token
                claims <- FirebaseAuthHandler.validateTokenAsync(token).flatMap {
                  case Right(claims) => Future.successful(claims)
                  case Left(_) => Future.failed(new UnauthorizedAccessException)
                }
                firebaseId = claims.getOrElse("user_id", "").asInstanceOf[String]
                
                // Get user from Firebase ID
                requestingUserOpt <- userService.findByFirebaseId(firebaseId)
                requestingUser <- requestingUserOpt match {
                  case Some(user) => Future.successful(user)
                  case None => Future.failed(new UserNotFoundException("User not found"))
                }
                
                // Check if user has access to this home
                hasAccess <- homeService.checkUserAccess(requestingUser.id, homeId)
                _ <- if (hasAccess) {
                  Future.successful(())
                } else {
                  Future.failed(new UnauthorizedAccessException)
                }
                
                // Get home items
                homeItems <- homeItemService.getHomeItems(
                  homeId, requestingUser.id, itemType, emergency, limit, offset
                )
              } yield {
                val responseJson = homeItems.toJson.compactPrint
                logger.info("GET /api/homes/{homeId}/items - Success response",
                  "homeId", homeId.toString,
                  "userId", requestingUser.id.toString,
                  "itemCount", homeItems.length,
                  "status", StatusCodes.OK.intValue,
                  "responseSize", responseJson.length)
                HttpResponse(
                  status = StatusCodes.OK,
                  entity = HttpEntity(ContentTypes.`application/json`, responseJson)
                )
              }

              onComplete(result) {
                case Success(response) => complete(response)
                case Failure(exception) =>
                  val errorStatus = exception match {
                    case _: UserNotFoundException => StatusCodes.NotFound
                    case _: UnauthorizedAccessException => StatusCodes.Forbidden
                    case _ => StatusCodes.InternalServerError
                  }
                  val errorMsg = exception.getMessage
                  logger.error("GET /api/homes/{homeId}/items - Error response", 
                    exception,
                    "homeId", homeId.toString,
                    "error", errorMsg,
                    "status", errorStatus.intValue)
                  complete(HttpResponse(
                    status = errorStatus,
                    entity = HttpEntity(ContentTypes.`application/json`, 
                      Map("error" -> exception.getMessage).toJson.compactPrint)
                  ))
              }
            }
            
          case _ =>
            val errorMsg = "Missing or invalid Authorization header"
            logger.error("GET /api/homes/{homeId}/items - Unauthorized (Missing auth)",
              "homeId", homeId.toString,
              "error", errorMsg,
              "status", StatusCodes.Unauthorized.intValue)
            complete(HttpResponse(
              status = StatusCodes.Unauthorized,
              entity = HttpEntity(ContentTypes.`application/json`, 
                s"""{"error": "$errorMsg"}""")
            ))
        }
      }
    }
  }

  def deleteHomeRoute: Route = cors(corsSettings) {
    path("api" / "homes" / JavaUUID) { homeId =>
      delete {
        optionalHeaderValueByName("Authorization") {
          case Some(authHeader) if authHeader.startsWith("Bearer ") =>
            val token = authHeader.substring(7)

            // Log incoming request
            logger.info("DELETE /api/homes/{homeId} request received",
              "homeId", homeId.toString,
              "hasAuthToken", "true")

            val result = for {
              // Validate Firebase token
              claims <- FirebaseAuthHandler.validateTokenAsync(token).flatMap {
                case Right(claims) => Future.successful(claims)
                case Left(_) => Future.failed(new UnauthorizedAccessException)
              }
              firebaseId = claims.getOrElse("user_id", "").asInstanceOf[String]

              // Get user from Firebase ID
              requestingUserOpt <- userService.findByFirebaseId(firebaseId)
              requestingUser <- requestingUserOpt match {
                case Some(user) => Future.successful(user)
                case None => Future.failed(new UserNotFoundException("User not found"))
              }

              // Check if user has access to this home
              hasAccess <- homeService.checkUserAccess(requestingUser.id, homeId)
              _ <- if (hasAccess) {
                Future.successful(())
              } else {
                Future.failed(new UnauthorizedAccessException)
              }

              // Delete the home (cascading deletes handled in service)
              _ <- homeService.deleteHome(homeId, requestingUser.id)
            } yield {
              logger.info("DELETE /api/homes/{homeId} - Success response",
                "homeId", homeId.toString,
                "userId", requestingUser.id.toString,
                "status", StatusCodes.NoContent.intValue)
              HttpResponse(
                status = StatusCodes.NoContent,
                entity = HttpEntity.Empty
              )
            }

            onComplete(result) {
              case Success(response) => complete(response)
              case Failure(exception) =>
                val errorStatus = exception match {
                  case _: UserNotFoundException => StatusCodes.NotFound
                  case _: UnauthorizedAccessException => StatusCodes.Forbidden
                  case ex if ex.getMessage.contains("not found") => StatusCodes.NotFound
                  case _ => StatusCodes.InternalServerError
                }
                val errorMsg = exception.getMessage
                logger.error("DELETE /api/homes/{homeId} - Error response",
                  exception,
                  "homeId", homeId.toString,
                  "error", errorMsg,
                  "status", errorStatus.intValue)
                complete(HttpResponse(
                  status = errorStatus,
                  entity = HttpEntity(ContentTypes.`application/json`,
                    Map("error" -> errorMsg).toJson.compactPrint)
                ))
            }

          case _ =>
            val errorMsg = "Missing or invalid Authorization header"
            logger.error("DELETE /api/homes/{homeId} - Unauthorized (Missing auth)",
              "homeId", homeId.toString,
              "error", errorMsg,
              "status", StatusCodes.Unauthorized.intValue)
            complete(HttpResponse(
              status = StatusCodes.Unauthorized,
              entity = HttpEntity(ContentTypes.`application/json`,
                s"""{"error": "$errorMsg"}""")
            ))
        }
      }
    }
  }

  def routes: Route = homesRoute ~ homeItemsRoute ~ deleteHomeRoute
}