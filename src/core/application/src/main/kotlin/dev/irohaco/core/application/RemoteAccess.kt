package dev.irohaco.core.application

import dev.irohaco.core.contracts.CredentialStore
import dev.irohaco.core.contracts.RemoteConnection
import dev.irohaco.core.contracts.RemoteModelStore

/** The connection [id] with its API key; throws once the user removed either. */
internal suspend fun RemoteModelStore.connect(id: String, credentials: CredentialStore): Pair<RemoteConnection, String> =
    checkNotNull(connection(id)) { "The connection is gone" } to checkNotNull(credentialRef(id)?.let(credentials::read)) { "The API key is gone" }
