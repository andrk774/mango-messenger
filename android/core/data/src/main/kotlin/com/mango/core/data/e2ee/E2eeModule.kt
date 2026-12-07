package com.mango.core.data.e2ee

import android.content.Context
import com.mango.core.data.session.AccountGuard
import com.mango.core.database.e2ee.E2eeDatabase
import com.mango.core.network.e2ee.E2eeRemoteDataSource
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Lazy bindings only; production screens do not opt into the staging relay. */
@Module
@InstallIn(SingletonComponent::class)
object E2eeModule {
    @Provides fun chatGateway(repository: EncryptedChatRepository): EncryptedChatGateway = repository
    @Provides @Singleton fun database(@ApplicationContext context: Context): E2eeDatabase = E2eeDatabase.open(context)
    @Provides @Singleton fun store(database: E2eeDatabase): MlsLocalStore = MlsLocalStore(database)
    @Provides @Singleton fun transport(api: E2eeRemoteDataSource, accounts: AccountGuard, binding:E2eeSessionBinding): MlsRelayTransport = AuthenticatedMlsRelayTransport(api, accounts, binding)
    @Provides @Singleton fun session(store: MlsLocalStore, transport: MlsRelayTransport): MlsRelaySession = MlsRelaySession(store, transport)
}
