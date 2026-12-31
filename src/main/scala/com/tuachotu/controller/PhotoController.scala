package com.tuachotu.controller

import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.server.Route
import akka.http.scaladsl.model._
import akka.http.scaladsl.model.{StatusCodes, Multipart}
import com.tuachotu.service.{PhotoService, S3Service, UserService}
import com.tuachotu.repository.{PhotoRepository, UserRepository}
import com.tuachotu.model.response.{PhotoResponseProtocol, PhotoUploadResponse, PhotoUploadResponseProtocol}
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
import akka.stream.Materializer

class PhotoController(private val access: AccountAccess, photoRepository: PhotoRepository)
    (implicit ec: ExecutionContext, mat: Materializer) {
  def this()(implicit ec: ExecutionContext, mat: Materializer) = this(AccountAccess.live, new PhotoRepository())
  implicit private val logger: Logger = LoggerUtil.getLogger(getClass)
  
  private val userRepository = new UserRepository()
  private lazy val s3Service = new S3Service()
  private val photoService = new PhotoService(photoRepository, s3Service)
  private val userService = new UserService(userRepository)

  import PhotoResponseProtocol._
  import PhotoUploadResponseProtocol._
  import com.tuachotu.model.request.{UpdatePhotoPrimaryRequest, UpdatePhotoPrimaryRequestJsonProtocol}
  import com.tuachotu.model.response.{UpdatePhotoPrimaryResponse, UpdatePhotoPrimaryResponseProtocol}
  import UpdatePhotoPrimaryRequestJsonProtocol._
  import UpdatePhotoPrimaryResponseProtocol._

  // Define CORS settings with allowed origins
  val corsSettings: CorsSettings = CorsSettings.defaultSettings
    .withAllowedOrigins(
      HttpOriginMatcher(
        HttpOrigin("http://localhost:3000"),
        HttpOrigin("https://home-owners.tech")
      )
    )
    .withAllowCredentials(true)

  // Authorize before any photo fetch, upload or signed URL generation.
  private def withPhotoTarget(run: (UUID, Boolean, AccountAccess.Actor) => Future[HttpResponse]): Route =
    parameterSeq { query =>
      access.authenticated() { actor =>
        val user = actor.user.id
        query match {
          case Seq((key, raw)) if key == "homeId" || key == "homeItemId" =>
            access.uuid(raw) match {
              case None => Future.successful(access.invalid)
              case Some(id) =>
                val item = key == "homeItemId"
                access.forInventory(actor, id, item) {
                  if (item) photoRepository.checkUserOwnsPhotoViaHomeItem(id, user)
                  else photoRepository.checkUserOwnsPhotoViaHome(id, user)
                }(run(id, item, actor))
            }
          case _ => Future.successful(access.invalid)
        }
      }
    }

  def photosRoute: Route = cors(corsSettings) {
    path("api" / "photos") {
      get {
        withPhotoTarget { (id, item, _) =>
          val photos = if (item) photoService.getPhotosByHomeItemId(id)
                       else photoService.getPhotosByHomeId(id)
          photos.map(rows => access.json(StatusCodes.OK, rows.toJson))
        }
      } ~
      post {
        extractRequest { request =>
          withPhotoTarget { (id, item, actor) =>
            akka.http.scaladsl.unmarshalling.Unmarshal(request.entity).to[Multipart.FormData]
              .map(Some(_)).recover { case scala.util.control.NonFatal(_) => None }
              .flatMap {
                case None => Future.successful(access.invalid)
                case Some(form) =>
                  processPhotoUpload(form, Option.when(item)(id), Option.unless(item)(id), actor)
                    .map(photo => access.created(s"/api/photos/${photo.id}", photo.toJson))
                    .recover { case _: IllegalArgumentException => access.invalid }
              }
          }
        }
      }
    }
  }

  private def processPhotoUpload(formData: Multipart.FormData, homeItemIdOpt: Option[UUID], homeIdOpt: Option[UUID], actor: AccountAccess.Actor): Future[PhotoUploadResponse] = {
    import akka.stream.scaladsl.Sink

    formData.parts.mapAsync(1) { part =>
      part.name match {
        case "photo" =>
          // Extract file information
          val filename = part.filename.getOrElse("photo.jpg")
          val contentType = part.entity.contentType.mediaType.toString()

          // Get the file data
          part.entity.dataBytes.runWith(Sink.fold(akka.util.ByteString.empty)(_ ++ _)).map { data =>
            Some((filename, contentType, data.toArray))
          }
        case _ =>
          part.entity.discardBytes()
          Future.successful(None)
      }
    }.runWith(Sink.headOption).flatMap {
      case Some(Some((filename, contentType, data))) =>
        require(filename.nonEmpty && !filename.exists(c => c == '/' || c == 92 || c.isControl))
        val photoId = UUID.randomUUID()
        // Keep the display name while avoiding replacement of a homeowner's object.
        val storageName = if (actor.admin) photoId.toString else filename
        // Determine context for S3 key and database record
        val (contextId, s3Key, dbHomeId, dbHomeItemId) = (homeItemIdOpt, homeIdOpt) match {
          case (Some(homeItemId), None) =>
            // Upload to home item context
            (homeItemId.toString, s"$homeItemId/$storageName", None, Some(homeItemId))
          case (None, Some(homeId)) =>
            // Upload to home context
            (homeId.toString, s"$homeId/$storageName", Some(homeId), None)
          case _ =>
            throw new IllegalArgumentException("Exactly one of homeItemId or homeId must be provided")
        }

        for {
          // Upload to S3
          _ <- upload(s3Key, data, contentType)

          // Create photo record in database
          photo = com.tuachotu.model.db.Photo(
            id = photoId,
            homeId = dbHomeId, // Set when uploading to home
            homeItemId = dbHomeItemId, // Set when uploading to home item
            userId = None, // Don't set userId when homeId or homeItemId is set
            s3Key = storageName,
            fileName = Some(filename),
            contentType = Some(contentType),
            caption = None,
            isPrimary = false,
            createdBy = Some(actor.user.id),
            createdAt = java.time.LocalDateTime.now()
          )

          // Save to database
          _ <- savePhotoToDatabase(photo)

          // Generate presigned URL for response
          photoUrl <- signed(contextId, storageName)

        } yield PhotoUploadResponse(
          id = photoId.toString,
          homeItemId = homeItemIdOpt.map(_.toString).getOrElse(""),
          fileName = filename,
          s3Key = s3Key,
          contentType = Some(contentType),
          caption = None,
          message = "Photo uploaded successfully",
          photoUrl = Some(photoUrl)
        )
      case _ =>
        Future.failed(new IllegalArgumentException("No photo file found in request"))
    }
  }

  protected def upload(key: String, bytes: Array[Byte], mime: String): Future[Unit] =
    s3Service.uploadFile(key, bytes, Some(mime))

  protected def signed(context: String, key: String): Future[String] =
    s3Service.generatePresignedUrlForContext(context, key)

  protected def savePhotoToDatabase(photo: com.tuachotu.model.db.Photo): Future[Unit] = {
    val sql = """
      INSERT INTO photos (id, home_id, home_item_id, user_id, s3_key, file_name, content_type, 
                         caption, is_primary, created_by, created_at) 
      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
    """
    
    import com.tuachotu.db.DatabaseConnection
    import java.sql.Timestamp
    
    val params = List(
      photo.id,
      photo.homeId.orNull,
      photo.homeItemId.orNull,
      photo.userId.orNull,
      photo.s3Key,
      photo.fileName.orNull,
      photo.contentType.orNull,
      photo.caption.orNull,
      photo.isPrimary,
      photo.createdBy.orNull,
      Timestamp.valueOf(photo.createdAt)
    )

    DatabaseConnection.executeUpdate(sql, params*).map { rowsAffected =>
      if (rowsAffected == 0) {
        throw new RuntimeException("Failed to save photo to database")
      }
      logger.info(s"Successfully saved photo ${photo.id} to database")
    }
  }

  def deletePhotoRoute: Route = cors(corsSettings) {
    path("api" / "photos" / JavaUUID) { photoId =>
      delete {
        optionalHeaderValueByName("Authorization") {
          case Some(authHeader) if authHeader.startsWith("Bearer ") =>
            val token = authHeader.substring(7)

            // Log incoming request
            logger.info("DELETE /api/photos/{photoId} request received",
              "photoId", photoId.toString,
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

              // Delete the photo (authorization checks handled in service)
              _ <- photoService.deletePhoto(photoId, requestingUser.id)
            } yield {
              logger.info("DELETE /api/photos/{photoId} - Success response",
                "photoId", photoId.toString,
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
                  case ex if ex.getMessage.contains("access denied") => StatusCodes.Forbidden
                  case _ => StatusCodes.InternalServerError
                }
                val errorMsg = exception.getMessage
                logger.error("DELETE /api/photos/{photoId} - Error response",
                  exception,
                  "photoId", photoId.toString,
                  "error", errorMsg,
                  "status", errorStatus.intValue)
                complete(HttpResponse(
                  status = errorStatus,
                  entity = HttpEntity(ContentTypes.`application/json`,
                    s"""{\"error\": \"$errorMsg\"}""")
                ))
            }

          case _ =>
            val errorMsg = "Missing or invalid Authorization header"
            logger.error("DELETE /api/photos/{photoId} - Unauthorized (Missing auth)",
              "photoId", photoId.toString,
              "error", errorMsg,
              "status", StatusCodes.Unauthorized.intValue)
            complete(HttpResponse(
              status = StatusCodes.Unauthorized,
              entity = HttpEntity(ContentTypes.`application/json`,
                s"""{\"error\": \"$errorMsg\"}""")
            ))
        }
      }
    }
  }

  def updatePhotoPrimaryRoute: Route = cors(corsSettings) {
    path("api" / "photos" / JavaUUID / "primary") { photoId =>
      patch {
        optionalHeaderValueByName("Authorization") {
          case Some(authHeader) if authHeader.startsWith("Bearer ") =>
            val token = authHeader.substring(7)

            entity(as[String]) { requestBody =>
              // Debug log for incoming request
              logger.debug("PATCH /api/photos/{photoId}/primary - Request received",
                "photoId", photoId.toString,
                "requestBody", requestBody,
                "hasAuthToken", "true")

              val result = for {
                // Parse request body
                request <- Try(requestBody.parseJson.convertTo[UpdatePhotoPrimaryRequest]) match {
                  case Success(req) =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - Request parsed",
                      "photoId", photoId.toString,
                      "isPrimary", req.isPrimary)
                    Future.successful(req)
                  case Failure(ex) =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - Failed to parse request",
                      "photoId", photoId.toString,
                      "error", ex.getMessage)
                    Future.failed(new IllegalArgumentException(s"Invalid request body: ${ex.getMessage}"))
                }

                // Validate Firebase token
                claims <- FirebaseAuthHandler.validateTokenAsync(token).flatMap {
                  case Right(claims) =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - Firebase token validated",
                      "photoId", photoId.toString,
                      "firebaseUid", claims.getOrElse("user_id", "unknown"))
                    Future.successful(claims)
                  case Left(error) =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - Firebase token validation failed",
                      "photoId", photoId.toString,
                      "error", error)
                    Future.failed(new UnauthorizedAccessException)
                }
                firebaseId = claims.getOrElse("user_id", "").asInstanceOf[String]

                // Get user from Firebase ID
                requestingUserOpt <- userService.findByFirebaseId(firebaseId)
                requestingUser <- requestingUserOpt match {
                  case Some(user) =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - User found",
                      "photoId", photoId.toString,
                      "userId", user.id.toString)
                    Future.successful(user)
                  case None =>
                    logger.debug("PATCH /api/photos/{photoId}/primary - User not found",
                      "photoId", photoId.toString,
                      "firebaseId", firebaseId)
                    Future.failed(new UserNotFoundException("User not found"))
                }

                // Update photo primary status
                response <- photoService.updatePhotoPrimary(photoId, request.isPrimary, requestingUser.id)
              } yield {
                val responseJson = response.toJson.compactPrint
                logger.debug("PATCH /api/photos/{photoId}/primary - Response generated",
                  "photoId", photoId.toString,
                  "isPrimary", request.isPrimary,
                  "responseBody", responseJson,
                  "status", StatusCodes.OK.intValue)
                logger.info("PATCH /api/photos/{photoId}/primary - Success",
                  "photoId", photoId.toString,
                  "isPrimary", request.isPrimary,
                  "status", StatusCodes.OK.intValue)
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
                    case _: UnauthorizedAccessException => StatusCodes.Unauthorized
                    case _: IllegalArgumentException => StatusCodes.BadRequest
                    case ex if ex.getMessage.contains("not found") => StatusCodes.NotFound
                    case ex if ex.getMessage.contains("access denied") => StatusCodes.Forbidden
                    case _ => StatusCodes.InternalServerError
                  }
                  val errorMsg = exception.getMessage
                  val errorJson = s"""{\"error\": \"$errorMsg\"}"""

                  // Use Info for 4XX, Error for 5XX
                  if (errorStatus.intValue >= 500) {
                    logger.error("PATCH /api/photos/{photoId}/primary - Server error",
                      exception,
                      "photoId", photoId.toString,
                      "error", errorMsg,
                      "status", errorStatus.intValue,
                      "responseBody", errorJson)
                  } else {
                    logger.info("PATCH /api/photos/{photoId}/primary - Client error",
                      "photoId", photoId.toString,
                      "error", errorMsg,
                      "status", errorStatus.intValue,
                      "responseBody", errorJson)
                  }

                  complete(HttpResponse(
                    status = errorStatus,
                    entity = HttpEntity(ContentTypes.`application/json`, errorJson)
                  ))
              }
            }

          case _ =>
            val errorMsg = "Missing or invalid Authorization header"
            val errorJson = s"""{\"error\": \"$errorMsg\"}"""
            logger.info("PATCH /api/photos/{photoId}/primary - Unauthorized",
              "photoId", photoId.toString,
              "error", errorMsg,
              "status", StatusCodes.Unauthorized.intValue,
              "responseBody", errorJson)
            complete(HttpResponse(
              status = StatusCodes.Unauthorized,
              entity = HttpEntity(ContentTypes.`application/json`, errorJson)
            ))
        }
      }
    }
  }

  def routes: Route = photosRoute ~ deletePhotoRoute ~ updatePhotoPrimaryRoute
}