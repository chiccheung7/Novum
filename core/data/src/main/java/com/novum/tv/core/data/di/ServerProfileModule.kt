package com.novum.tv.core.data.di

import com.novum.tv.data.session.DataStoreServerProfileStore
import com.novum.tv.data.session.ServerProfileStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ServerProfileModule {
    @Binds
    @Singleton
    abstract fun bindServerProfileStore(store: DataStoreServerProfileStore): ServerProfileStore
}
