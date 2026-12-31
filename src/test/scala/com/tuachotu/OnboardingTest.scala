package com.tuachotu

import akka.actor.ActorSystem
import akka.http.scaladsl.model._
import akka.http.scaladsl.server.Directives._
import akka.http.scaladsl.server.Route
import com.tuachotu.controller._
import com.tuachotu.model.db._
import com.tuachotu.repository._
import com.tuachotu.service._
import java.time.LocalDateTime
import java.util.UUID
import scala.collection.concurrent.TrieMap
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._
import spray.json._

/** In-process Akka HTTP checks. No network, Firebase, PostgreSQL or AWS credentials. */
object OnboardingTest {
  def main(args: Array[String]): Unit = {
    implicit val system: ActorSystem = ActorSystem("onboarding-test")
    implicit val ec: ExecutionContext = system.dispatcher
    def await[A](f: Future[A]): A = Await.result(f, 10.seconds)
    try {
      val people = TrieMap.empty[String, User]
      val properties = TrieMap.empty[UUID, Home]
      val now = LocalDateTime.now()
      for (uid <- List("operator", "alice", "bob")) {
        people(uid) = User(UUID.randomUUID(), uid, Some(uid), None, None, None, None, None, now, now, None)
      }
      val operator = people("operator").id
      val alice = people("alice").id
      val bob = people("bob").id
      def role(id: UUID) = if (id == operator) "AD" else "HO"
      val registrations = new java.util.concurrent.atomic.AtomicInteger()
      val records = new UserRepository() {
        override def findByFirebaseId(uid: String) = Future.successful(people.get(uid))
        override def findById(id: UUID) = Future.successful(people.values.find(_.id == id))
        override def registerHomeowner(user: User) = {
          registrations.incrementAndGet()
          Future.successful(people.putIfAbsent(user.firebaseUid, user).isEmpty)
        }
        override def page(filter: Option[String], limit: Int, offset: Long) =
          Future.successful(people.values.filter(u => filter.forall(_ == role(u.id)))
            .toList.sortBy(_.firebaseUid).drop(offset.toInt).take(limit).map(u => u -> Seq(role(u.id))))
      }
      var assigned = "AD"
      val roles = new UserRoleService(new UserRoleRepository(), new RoleRepository()) {
        override def getRoleNamesByUserId(id: UUID) = Future.successful(Seq(if (id == operator) assigned else role(id)))
      }
      val inventoryItem = UUID.randomUUID()
      val homes = new HomeRepository() {
        override def inventoryTargetExists(id: UUID, item: Boolean) =
          Future.successful(if (item) id == inventoryItem else properties.values.exists(_.id == id))
        override def checkUserHomeAccess(user: UUID, home: UUID) =
          Future.successful(Option.when(properties.get(user).exists(_.id == home))("owner"))
        override def createOwnedHome(home: Home, owner: UUID) =
          Future.successful(properties.putIfAbsent(owner, home).isEmpty)
        override def findHomesByUserId(id: UUID) =
          Future.successful(properties.get(id).map(h => HomeWithOwnership(h, "owner", 0, 0, 0, 0)).toList)
      }
      val access = new AccountAccess(new UserService(records), roles,
        token => Future.successful(Option.when(token != "invalid")(
          Map("user_id" -> token, "role" -> "AD"))),
        uid => uid match {
          case "carol" => Future.successful(Some(Map("name" -> "Carol")))
          case "oversize" => Future.successful(Some(Map("phone_number" -> "1".repeat(16))))
          case "unavailable" => Future.failed(new RuntimeException("private error details"))
          case _ => Future.successful(None)
        }, homes)
      var stored = Option.empty[Photo]
      val photoRecords = new PhotoRepository() {
        override def findPhotoById(id: UUID) = Future.successful(stored.filter(_.id == id))
        override def checkUserOwnsPhotoViaHome(id: UUID, user: UUID) =
          Future.successful(properties.get(user).exists(_.id == id))
        override def checkUserOwnsPhotoViaHomeItem(id: UUID, user: UUID) =
          Future.successful(user == bob && id == inventoryItem)
        override def findPhotosByHomeId(id: UUID) = Future.successful(Nil)
        override def findPhotosByHomeItemId(id: UUID) = Future.successful(Nil)
      }
      implicit val materializer: akka.stream.Materializer = akka.stream.Materializer(system)
      var creator = Option.empty[UUID]
      val items = new HomeItemRepository() {
        override def createHomeItem(row: HomeItem) = {
          creator = row.createdBy
          Future.successful(row)
        }
        override def findItemsByHomeId(id: UUID, kind: Option[String], emergency: Option[Boolean],
            limit: Int, offset: Int) = Future.successful(Nil)
      }
      val photos = new PhotoController(access, photoRecords) {
        override protected def upload(key: String, bytes: Array[Byte], mime: String) = {
          require(bytes.sameElements(Array[Byte](1, 2)))
          Future.successful(())
        }
        override protected def signed(context: String, key: String) = Future.successful("test")
        override protected def savePhotoToDatabase(photo: Photo) = {
          stored = Some(photo)
          Future.successful(())
        }
      }
      val handler = Route.toFunction(new UserController(access).routes ~
        new HomeController(access, new HomeService(homes), items).routes ~
        new HomeItemController(access, new HomeService(homes), items).routes ~
        photos.routes)
      var checks = 0
      def request(token: String, path: String, expected: Int, body: String = ""): JsValue = {
        val headers = if (token.isEmpty) Nil else List(
          akka.http.scaladsl.model.headers.RawHeader("Authorization", "Bearer " + token))
        val req = HttpRequest(uri = "/api/" + path, headers = headers)
        val response = await(handler(if (body.isEmpty) req else req.withMethod(HttpMethods.POST)
          .withEntity(HttpEntity(ContentTypes.`application/json`, body))))
        val raw = await(response.entity.toStrict(5.seconds)).data.utf8String
        assert(response.status.intValue == expected, s"$path expected $expected got ${response.status} $raw")
        val json = raw.parseJson
        if (expected >= 400) assert(json.asJsObject.fields.keySet == Set("error"))
        if (expected == 201) {
          val id = json.asJsObject.fields("id").asInstanceOf[JsString].value
          assert(response.headers.exists(h => h.is("location") && h.value == s"/api/$path/$id"))
        }
        checks += 1
        json
      }
      def browserLogin(origin: String, expected: StatusCode): Unit = {
        import akka.http.scaladsl.model.headers.{HttpOrigin, Origin, RawHeader}
        val response = await(handler(HttpRequest(uri = "/api/users/login", headers = List(
          Origin(HttpOrigin(origin)), RawHeader("Authorization", "Bearer bob")))))
        assert(response.status == expected)
        val allowed = response.headers.filter(_.is("access-control-allow-origin")).map(_.value)
        if (expected == StatusCodes.OK) {
          assert(allowed == List(origin))
          val body = await(response.entity.toStrict(5.seconds)).data.utf8String.parseJson.asJsObject
          assert(body.fields("id") == JsString(bob.toString))
          assert(body.fields("roleType") == JsString("HO"))
        } else assert(allowed.isEmpty)
        checks += 1
      }
      browserLogin("https://home-pro.tech", StatusCodes.OK)
      browserLogin("https://home-owners.tech", StatusCodes.OK)
      browserLogin("http://localhost:3000", StatusCodes.OK)
      browserLogin("https://home-pro.tech.invalid", StatusCodes.Forbidden)
      request("", "users", 401)
      request("", "users/login", 401)
      request("invalid", "users/login", 401)
      val notRegistered = JsObject("error" -> JsString("User is not registered."))
      val beforeLogin = people.toMap
      assert(request("carol", "users/login", 403) == notRegistered)
      assert(request("carol", "users/login", 403) == notRegistered)
      people("alice") = beforeLogin("alice").copy(deletedAt = Some(now))
      assert(request("alice", "users/login", 403) == notRegistered)
      assert(people("alice").deletedAt.contains(now))
      people("alice") = beforeLogin("alice")
      assert(people.toMap == beforeLogin && registrations.get() == 0)
      assigned = "admin"
      request("operator", "users", 403)
      assigned = "AD"
      request("operator", "users/login", 200)
      request("alice", "users/login", 200)
      request("unregistered", "users", 403)
      request("alice", "users", 403)
      request("alice", s"users/$alice", 200)
      request("alice", s"users/$bob", 403)
      request("operator", s"users/$bob", 200)
      request("operator", "users/bad", 400)
      request("operator", s"users/${UUID.randomUUID()}", 404)
      for (q <- List("limit=101", "limit=0", "page=0", "limit=1&limit=2", "role=", "offset=1"))
        request("operator", "users?" + q, 400)
      val page = request("operator", "users?role=HO&page=2&limit=1", 200)
      assert(page.asInstanceOf[JsArray].elements.head.asJsObject.fields("id") == JsString(bob.toString))
      val registration = """{"firebaseUid":"carol"}"""
      request("alice", "users", 403, registration)
      request("operator", "users", 400, """{"firebaseUid":"carol","role":"AD"}""")
      request("operator", "users", 400, "{")
      request("operator", "users", 404, """{"firebaseUid":"unknown"}""")
      request("operator", "users", 400, """{"firebaseUid":"oversize"}""")
      val failure = request("operator", "users", 500, """{"firebaseUid":"unavailable"}""")
      assert(!failure.compactPrint.contains("private error details"))
      assert(people.size == 3 && !people.contains("carol"))
      val registered = request("operator", "users", 201, registration)
      assert(people("carol").createdBy.contains(operator.toString))
      request("operator", "users", 409, registration)
      assert(request("carol", "users/login", 200) == registered && people.size == 4)
      request("carol", "users", 403)
      assert(request("carol", "users/login", 200) == registered)
      assert(people.size == 4 && registrations.get() == 1)
      val body = s"""{"name":"Garden","userId":"$bob","metadata":{"type":"house"}}"""
      request("alice", "homes", 403, body)
      request("operator", "homes", 400, """{"userId":null,"name":"A"}""")
      request("operator", "homes", 400, """{"name":"A","createdBy":"spoof"}""")
      request("operator", "homes", 400, """{"name":" "}""")
      request("operator", "homes", 404, s"""{"userId":"${UUID.randomUUID()}","name":"A"}""")
      assigned = "HE"
      request("operator", s"homes?userId=$bob", 403)
      assigned = "AD"
      assert(properties.isEmpty)
      request("operator", "homes", 201, body)
      assert(properties(bob).createdBy == operator && !properties.contains(operator))
      request("operator", "homes", 409, body)
      request("alice", "homes", 201, """{"name":"Cabin"}""")
      assert(properties(alice).createdBy == alice)
      request("alice", s"homes?userId=$bob", 403)
      request("alice", "homes", 400)
      request("alice", "homes?userId=bad", 400)
      request("alice", s"homes?userId=$alice&userId=$bob", 400)
      val own = request("bob", s"homes?userId=$bob", 200)
      assert(own.compactPrint.contains("Garden") && !own.compactPrint.contains("Cabin"))
      assert(request("operator", s"homes?userId=$bob", 200) == own)
      // DELETE still requires home membership, including for the AD creator.
      assert(!await(new HomeService(homes).checkUserAccess(operator, properties(bob).id)))
      val deleteGuard = new PhotoService(photoRecords, new S3Service() {
        override def deleteFile(key: String) = Future.failed(new AssertionError("unexpected S3 delete"))
      })
      val inventory = s"homes/${properties(bob).id}/items"
      val payload = """{"name":"Pump","itemType":"appliance","isEmergency":false,"data":"{}"}"""
      request("", inventory, 401)
      request("alice", inventory, 403)
      request("alice", inventory, 403, payload)
      request("operator", inventory, 200)
      request("operator", inventory + "?limit=0", 400)
      request("operator", inventory, 400, payload.replace("appliance", "bad"))
      request("operator", inventory, 400, payload.dropRight(1) + ""","role":"AD"}""")
      request("operator", s"homes/${UUID.randomUUID()}/items", 404, payload)
      request("operator", inventory, 201, payload)
      assert(creator.contains(operator))
      request("bob", inventory, 201, payload)
      assert(creator.contains(bob))
      request("operator", s"photos?homeItemId=${UUID.randomUUID()}", 404, "{}")
      for (path <- List(s"photos?homeItemId=$inventoryItem", s"photos?homeId=${properties(bob).id}")) {
        val form = Multipart.FormData(Multipart.FormData.BodyPart("photo",
          HttpEntity(ContentTypes.NoContentType, Array[Byte](1, 2)), Map("filename" -> "pump.jpg")))
        val upload = HttpRequest(HttpMethods.POST, uri = "/api/" + path,
          headers = List(akka.http.scaladsl.model.headers.RawHeader("Authorization", "Bearer operator")),
          entity = form.toEntity())
        val response = await(handler(upload))
        assert(response.status == StatusCodes.Created, response.toString)
        val row = stored.get
        assert(await(deleteGuard.deletePhoto(row.id, operator).failed).getMessage.contains("access denied"))
        assert(row.createdBy.contains(operator) && row.fileName.contains("pump.jpg"))
        assert(row.s3Key == row.id.toString && row.homeItemId.orElse(row.homeId).get.toString == path.split("=").last)
        assert(response.headers.exists(_.value == s"/api/photos/${row.id}"))
        checks += 1
        request("operator", path, 200)
        request("operator", path, 400, "{}")
        assert(request("bob", path, 200) == JsArray())
        request("alice", path, 403)
        request("alice", path, 403, "{}")
        request("bob", path, 400, "{}")
      }
      request("bob", "photos", 400)
      request("bob", s"photos?homeItemId=$inventoryItem&homeId=${properties(bob).id}", 400)
      println(s"Passed $checks HTTP scenarios")
    } finally await(system.terminate())
  }
}
