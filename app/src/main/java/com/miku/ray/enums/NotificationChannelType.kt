package com.miku.ray.enums

enum class NotificationChannelType(
    val channelId: String,
    val channelName: String,
    val notificationId: Int
) {
    SUBSCRIPTION_UPDATE(
        channelId = "subscription_update_channel",
        channelName = "Subscription Update Service",
        notificationId = 13
    ),
    CORE_TEST(
        channelId = "core_test_channel",
        channelName = "Core Test Service",
        notificationId = 12
    ),
    COUNTRY_CODE_TEST(
        channelId = "country_code_test_channel",
        channelName = "Country Code Test Service",
        notificationId = 14
    )
}
