package com.mrsep.musicrecognizer.core.datastore

import androidx.datastore.core.DataMigration

// Unrecognized recordings are kept by default now. Apply that once to existing installs that
// still ignore them; the option can be changed back in the preferences afterwards
internal object KeepUnrecognizedRecordingsMigration : DataMigration<UserPreferencesProto> {

    override suspend fun shouldMigrate(currentData: UserPreferencesProto) =
        !currentData.hasDoneKeepUnrecognizedRecordingsMigration

    override suspend fun migrate(currentData: UserPreferencesProto) = currentData.copy {
        if (currentData.fallbackPolicy.noMatches == UserPreferencesProto.FallbackActionProto.IGNORE) {
            fallbackPolicy = currentData.fallbackPolicy.copy {
                noMatches = UserPreferencesProto.FallbackActionProto.SAVE
            }
        }
        hasDoneKeepUnrecognizedRecordingsMigration = true
    }

    override suspend fun cleanUp() = Unit
}
