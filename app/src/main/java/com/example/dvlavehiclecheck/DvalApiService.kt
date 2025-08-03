package com.example.dvlavehiclecheck // Use your app's package name

import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

interface DvlaApiService {

    @POST("vehicle-enquiry/v1/vehicles")
    suspend fun getVehicleDetails(
        @Header("x-api-key") apiKey: String,
        @Body request: VehicleRequest
    ): Response<VehicleDetailsResponse>
}

// Helper object to create a single instance of the service
object RetrofitClient {
    private const val BASE_URL = "https://driver-vehicle-licensing.api.gov.uk/"

    val instance: DvlaApiService by lazy {
        val retrofit = Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
        retrofit.create(DvlaApiService::class.java)
    }
}