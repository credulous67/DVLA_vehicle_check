package com.example.dvlavehiclecheck // Use your app's package name

import com.google.gson.annotations.SerializedName

// Data class for the request body
data class VehicleRequest(
    val registrationNumber: String
)

// Data class for the successful response body
data class VehicleDetailsResponse(
    @SerializedName("registrationNumber")
    val registrationNumber: String?,

    @SerializedName("make")
    val make: String?,

    @SerializedName("yearOfManufacture")
    val yearOfManufacture: Int?,

    @SerializedName("colour")
    val colour: String?,

    @SerializedName("taxStatus")
    val taxStatus: String?,

    @SerializedName("taxDueDate")
    val taxDueDate: String?,

    @SerializedName("motStatus")
    val motStatus: String?,

    @SerializedName("motExpiryDate")
    val motExpiryDate: String?
)