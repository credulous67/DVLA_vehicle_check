package com.example.dvlavehiclecheck

import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Query

// --- 1. Vision API Data Models ---
data class VisionRequest(val requests: List<AnnotateRequest>)
data class AnnotateRequest(val image: VisionImage, val features: List<Feature>)
data class VisionImage(val content: String) // This will be the Base64 string
data class Feature(val type: String = "LABEL_DETECTION", val maxResults: Int = 15)

data class VisionResponse(val responses: List<AnnotateResponse>)
data class AnnotateResponse(val labelAnnotations: List<LabelAnnotation>?)
data class LabelAnnotation(val description: String, val score: Float)

// --- 2. The Retrofit Interface ---
interface VisionService {
    @POST("v1/images:annotate")
    suspend fun annotateImage(
        @Query("key") apiKey: String,
        @Body request: VisionRequest
    ): Response<VisionResponse>
}

// --- 3. The Retrofit Client Singleton ---
object VisionClient {
    private const val BASE_URL = "https://vision.googleapis.com/"

    val service: VisionService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(VisionService::class.java)
    }
}