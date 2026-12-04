/*
 * Copyright 2026 DeNA Co., Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package packetproxy.extensions.mcp.tools

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import packetproxy.model.Packet
import packetproxy.model.Packets
import packetproxy.util.Logging.log

/** ジョブの状況を取得するツール */
class JobStatusTool : AuthenticatedMCPTool() {

  override val name: String = "get_job_status"

  override val description: String =
    "Get status information for jobs created by send tools (resend_packet/bulk_send/call_vulcheck_helper). " +
      "Returns job details including request/response packet counts and completion status."

  override val inputSchema: JsonObject
    get() {
      val schema = JsonObject()

      val jobIdProp = JsonObject()
      jobIdProp.addProperty("type", "string")
      jobIdProp.addProperty(
        "description",
        "Job ID to get status for. If not provided, returns status for all jobs.",
      )
      schema.add("job_id", jobIdProp)

      return addAccessTokenToSchema(schema)
    }

  @Throws(Exception::class)
  override fun executeAuthenticated(arguments: JsonObject): JsonObject {
    log("JobStatusTool called with arguments: " + getSafeArgumentsString(arguments))

    val jobId: String? = if (arguments.has("job_id")) arguments.get("job_id").asString else null

    return if (jobId != null && !jobId.trim().isEmpty()) {
      // 特定のジョブの詳細を取得
      getJobDetail(jobId)
    } else {
      // 全ジョブの概要を取得
      getAllJobsStatus()
    }
  }

  /** 特定のジョブの詳細情報を取得 */
  @Throws(Exception::class)
  private fun getJobDetail(jobId: String): JsonObject {
    log("JobStatusTool: Getting detail for job $jobId")

    // job_idが一致するパケットを取得
    val allPackets: List<Packet> = Packets.getInstance().queryAll()
    val jobPackets: MutableList<Packet> = ArrayList()

    log("JobStatusTool: Searching for job " + jobId + " in " + allPackets.size + " total packets")

    for (packet in allPackets) {
      val packetJobId: String? = packet.jobId
      if (packetJobId != null) {
        log("JobStatusTool: Packet " + packet.id + " has job_id: " + packetJobId)
      }
      if (jobId == packetJobId) {
        jobPackets.add(packet)
        log("JobStatusTool: Found matching packet " + packet.id + " for job " + jobId)
      }
    }

    log("JobStatusTool: Found " + jobPackets.size + " packets for job " + jobId)

    if (jobPackets.isEmpty()) {
      throw IllegalArgumentException("Job not found: $jobId")
    }

    // temporary_id ごとにパケットを整理
    val jobRequests: MutableMap<String, JobRequest> = HashMap()

    for (packet in jobPackets) {
      val temporaryId: String? = packet.temporaryId
      if (temporaryId == null || temporaryId.trim().isEmpty()) {
        continue
      }

      val jobRequest = jobRequests.computeIfAbsent(temporaryId) { JobRequest() }
      jobRequest.temporaryId = temporaryId

      if (packet.direction == Packet.Direction.CLIENT) {
        // リクエストパケット
        jobRequest.requestPacketId = packet.id
        jobRequest.hasRequest = true
      } else if (packet.direction == Packet.Direction.SERVER) {
        // レスポンスパケット
        jobRequest.responsePacketId = packet.id
        jobRequest.hasResponse = true
      }
    }

    // 結果を構築
    val result = JsonObject()
    result.addProperty("job_id", jobId)
    result.addProperty("total_requests", jobRequests.size)

    var requestsSent = 0
    var responsesReceived = 0

    for (jobRequest in jobRequests.values) {
      if (jobRequest.hasRequest) {
        requestsSent++
      }
      if (jobRequest.hasResponse) {
        responsesReceived++
      }
    }

    result.addProperty("requests_sent", requestsSent)
    result.addProperty("responses_received", responsesReceived)

    // ジョブの状態を判定
    val status: String =
      if (requestsSent == 0) {
        "created"
      } else if (requestsSent < jobRequests.size) {
        "sending_requests"
      } else if (responsesReceived == 0) {
        "requests_sent"
      } else if (responsesReceived < requestsSent) {
        "receiving_responses"
      } else {
        "completed"
      }
    result.addProperty("status", status)

    // 各リクエストの詳細
    val requestsArray = JsonArray()
    for (jobRequest in jobRequests.values) {
      val reqObj = JsonObject()
      reqObj.addProperty("temporary_id", jobRequest.temporaryId)
      reqObj.addProperty("has_request", jobRequest.hasRequest)
      reqObj.addProperty("has_response", jobRequest.hasResponse)

      if (jobRequest.hasRequest) {
        reqObj.addProperty("request_packet_id", jobRequest.requestPacketId)
      }
      if (jobRequest.hasResponse) {
        reqObj.addProperty("response_packet_id", jobRequest.responsePacketId)
      }

      requestsArray.add(reqObj)
    }
    result.add("requests", requestsArray)

    log(
      "JobStatusTool: Job " +
        jobId +
        " has " +
        requestsSent +
        " requests sent, " +
        responsesReceived +
        " responses received, status: " +
        status
    )

    return result
  }

  /** 全ジョブの概要を取得 */
  @Throws(Exception::class)
  private fun getAllJobsStatus(): JsonObject {
    log("JobStatusTool: Getting status for all jobs")

    // 全パケットからjob_idが設定されているものを取得
    val allPackets: List<Packet> = Packets.getInstance().queryAll()
    val jobs: MutableMap<String, JobSummary> = HashMap()

    log("JobStatusTool: Total packets in database: " + allPackets.size)

    var packetsWithJobId = 0
    for (packet in allPackets) {
      val jobId: String? = packet.jobId
      if (jobId == null || jobId.trim().isEmpty()) {
        continue
      }

      packetsWithJobId++
      log(
        "JobStatusTool: Found packet " +
          packet.id +
          " with job_id: " +
          jobId +
          ", temporary_id: " +
          packet.temporaryId
      )

      val jobSummary = jobs.computeIfAbsent(jobId) { JobSummary() }
      jobSummary.jobId = jobId

      val temporaryId: String? = packet.temporaryId
      if (temporaryId != null && !temporaryId.trim().isEmpty()) {
        jobSummary.temporaryIds.add(temporaryId)

        if (packet.direction == Packet.Direction.CLIENT) {
          jobSummary.requestsSent++
        } else if (packet.direction == Packet.Direction.SERVER) {
          jobSummary.responsesReceived++
        }
      }
    }

    log("JobStatusTool: Found $packetsWithJobId packets with job_id")

    // 結果を構築
    val result = JsonObject()
    result.addProperty("total_jobs", jobs.size)

    val jobsArray = JsonArray()
    for (jobSummary in jobs.values) {
      val jobObj = JsonObject()
      jobObj.addProperty("job_id", jobSummary.jobId)
      jobObj.addProperty("total_requests", jobSummary.temporaryIds.size)
      jobObj.addProperty("requests_sent", jobSummary.requestsSent)
      jobObj.addProperty("responses_received", jobSummary.responsesReceived)

      // ステータスを判定
      val status: String =
        if (jobSummary.requestsSent == 0) {
          "created"
        } else if (jobSummary.responsesReceived == 0) {
          "requests_sent"
        } else if (jobSummary.responsesReceived < jobSummary.requestsSent) {
          "receiving_responses"
        } else {
          "completed"
        }
      jobObj.addProperty("status", status)

      jobsArray.add(jobObj)
    }
    result.add("jobs", jobsArray)

    log("JobStatusTool: Found " + jobs.size + " jobs")
    return result
  }

  /** ジョブのリクエスト情報 */
  private class JobRequest {
    var temporaryId: String? = null
    var hasRequest: Boolean = false
    var hasResponse: Boolean = false
    var requestPacketId: Int = -1
    var responsePacketId: Int = -1
  }

  /** ジョブの概要情報 */
  private class JobSummary {
    var jobId: String? = null
    val temporaryIds: MutableList<String> = ArrayList()
    var requestsSent: Int = 0
    var responsesReceived: Int = 0
  }
}
