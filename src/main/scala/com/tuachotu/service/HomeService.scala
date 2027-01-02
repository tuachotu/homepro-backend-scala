package com.tuachotu.service

import com.tuachotu.model.db.{Home, HomeWithOwnership}
import com.tuachotu.model.request.AddHomeRequest
import com.tuachotu.model.response.{AddHomeResponse, HomeResponse, HomeStatsResponse}
import com.tuachotu.repository.HomeRepository
import com.tuachotu.util.LoggerUtil
import com.tuachotu.util.LoggerUtil.Logger
import spray.json._
import spray.json.DefaultJsonProtocol._

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import scala.concurrent.{ExecutionContext, Future}

class HomeService(
  homeRepository: HomeRepository
)(implicit ec: ExecutionContext) {
  
  implicit private val logger: Logger = LoggerUtil.getLogger(getClass)
  private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

  def getHomesByUserId(userId: UUID): Future[List[HomeResponse]] = {
    for {
      homesWithOwnership <- homeRepository.findHomesByUserId(userId)
    } yield {
      val homeResponses = homesWithOwnership.map(convertToHomeResponse)
      logger.info(s"Retrieved ${homeResponses.length} homes for user ID: $userId")
      homeResponses
    }
  }

  def checkUserAccess(userId: UUID, homeId: UUID): Future[Boolean] = {
    homeRepository.checkUserHomeAccess(userId, homeId).map(_.isDefined)
  }

  def getUserRole(userId: UUID, homeId: UUID): Future[Option[String]] = {
    homeRepository.checkUserHomeAccess(userId, homeId)
  }

  def createHome(request: AddHomeRequest, owner: UUID, actor: UUID): Future[Option[AddHomeResponse]] = {
    val now = LocalDateTime.now()
    val home = Home(
      id = UUID.randomUUID(), address = request.address, name = Some(request.name),
      isPrimary = true, metadata = request.metadata.fold("{}")(_.toJson.compactPrint),
      createdAt = now, createdBy = actor, updatedAt = now, updatedBy = Some(actor)
    )
    homeRepository.createOwnedHome(home, owner).map { inserted =>
      Option.when(inserted)(AddHomeResponse.fromDbModel(home))
    }
  }

  def deleteHome(homeId: UUID, userId: UUID): Future[Unit] = {
    for {
      // Verify home exists and user has access
      userRole <- homeRepository.checkUserHomeAccess(userId, homeId)
      _ <- userRole match {
        case Some(_) => Future.successful(())
        case None => Future.failed(new RuntimeException("Home not found or access denied"))
      }

      // Delete in correct order: photos first, then home items, then home ownership, then home
      _ <- homeRepository.deletePhotosByHomeId(homeId)
      _ <- homeRepository.deleteHomeItemsByHomeId(homeId)
      _ <- homeRepository.deleteHomeOwnershipByHomeId(homeId)
      _ <- homeRepository.deleteHome(homeId)

    } yield {
      logger.info(s"Successfully deleted home $homeId by user $userId",
        "homeId", homeId.toString,
        "deletedBy", userId.toString)
    }
  }

  private def convertToHomeResponse(homeWithOwnership: HomeWithOwnership): HomeResponse = {
    val home = homeWithOwnership.home
    
    HomeResponse(
      id = home.id.toString,
      name = home.name,
      address = home.address,
      role = homeWithOwnership.userRole,
      created_at = home.createdAt.format(dateFormatter),
      updated_at = home.updatedAt.format(dateFormatter),
      stats = HomeStatsResponse(
        total_items = homeWithOwnership.totalItems,
        total_observations = homeWithOwnership.totalObservations,
        total_photos = homeWithOwnership.totalPhotos,
        emergency_items = homeWithOwnership.emergencyItems,
        total_notes = homeWithOwnership.totalNotes
      )
    )
  }
}