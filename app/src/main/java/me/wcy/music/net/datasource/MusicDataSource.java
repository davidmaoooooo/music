/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package me.wcy.music.net.datasource;

import static me.wcy.music.utils.ModelExKt.SCHEME_NETEASE;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.util.Assertions;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.datasource.ContentDataSource;
import androidx.media3.datasource.DataSchemeDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.FileDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.RawResourceDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.datasource.UdpDataSource;

import com.google.errorprone.annotations.CanIgnoreReturnValue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import me.wcy.music.net.MusicCacheManager;
import me.wcy.music.net.NeteaseHeaders;
import me.wcy.music.source.ThirdPartySourceDebugLogger;

/**
 * <p>
 * A copy of {@link DefaultDataSource} which support get real url when play.
 * </p>
 * <p>
 * A {@link DataSource} that supports multiple URI schemes. The supported schemes are:
 *
 * <ul>
 *   <li><b>{@code file}</b>: For fetching data from a local file (e.g. {@code
 *       file:///path/to/media/media.mp4}, or just {@code /path/to/media/media.mp4} because the
 *       implementation assumes that a URI without a scheme is a local file URI).
 *   <li><b>{@code asset}</b>: For fetching data from an asset in the application's APK (e.g. {@code
 *       asset:///media.mp4}).
 *   <li><b>{@code rawresource}</b>: For fetching data from a raw resource in the application's APK
 *       (e.g. {@code rawresource:///resourceId}, where {@code rawResourceId} is the integer
 *       identifier of the raw resource).
 *   <li><b>{@code android.resource}</b>: For fetching data in the application's APK (e.g. {@code
 *       android.resource:///resourceId} or {@code android.resource://resourceType/resourceName}).
 *       See {@link RawResourceDataSource} for more information about the URI form.
 *   <li><b>{@code content}</b>: For fetching data from a content URI (e.g. {@code
 *       content://authority/path/123}).
 *   <li><b>{@code rtmp}</b>: For fetching data over RTMP. Only supported if the project using
 *       ExoPlayer has an explicit dependency on ExoPlayer's RTMP extension.
 *   <li><b>{@code data}</b>: For parsing data inlined in the URI as defined in RFC 2397.
 *   <li><b>{@code udp}</b>: For fetching data over UDP (e.g. {@code udp://something.com/media}).
 *   <li><b>{@code http(s)}</b>: For fetching data over HTTP and HTTPS (e.g. {@code
 *       https://www.something.com/media.mp4}), if constructed using {@link
 *       #MusicDataSource(Context, String, boolean)}, or any other schemes supported by a base
 *       data source if constructed using {@link #MusicDataSource(Context, DataSource)}.
 * </ul>
 */
@UnstableApi
public final class MusicDataSource implements DataSource {

    /**
     * {@link DataSource.Factory} for {@link MusicDataSource} instances.
     */
    public static final class Factory implements DataSource.Factory {

        private final Context context;
        private final DataSource.Factory baseDataSourceFactory;
        @Nullable
        private TransferListener transferListener;

        /**
         * Creates an instance.
         *
         * @param context A context.
         */
        public Factory(Context context) {
            this(
                    context,
                    new DefaultHttpDataSource.Factory()
                            .setUserAgent(NeteaseHeaders.INSTANCE.getUserAgent())
                            .setAllowCrossProtocolRedirects(true)
            );
        }

        /**
         * Creates an instance.
         *
         * @param context               A context.
         * @param baseDataSourceFactory The {@link DataSource.Factory} to be used to create base {@link
         *                              DataSource DataSources} for {@link MusicDataSource} instances. The base {@link
         *                              DataSource} is normally an {@link HttpDataSource}, and is responsible for fetching data
         *                              over HTTP and HTTPS, as well as any other URI schemes not otherwise supported by {@link
         *                              MusicDataSource}.
         */
        public Factory(Context context, DataSource.Factory baseDataSourceFactory) {
            this.context = context.getApplicationContext();
            this.baseDataSourceFactory = baseDataSourceFactory;
        }

        /**
         * Sets the {@link TransferListener} that will be used.
         *
         * <p>The default is {@code null}.
         *
         * <p>See {@link DataSource#addTransferListener(TransferListener)}.
         *
         * @param transferListener The listener that will be used.
         * @return This factory.
         */
        @CanIgnoreReturnValue
        @UnstableApi
        public Factory setTransferListener(@Nullable TransferListener transferListener) {
            this.transferListener = transferListener;
            return this;
        }

        @UnstableApi
        @Override
        public MusicDataSource createDataSource() {
            MusicDataSource dataSource =
                    new MusicDataSource(context, baseDataSourceFactory.createDataSource());
            if (transferListener != null) {
                dataSource.addTransferListener(transferListener);
            }
            return dataSource;
        }
    }

    private static final String TAG = "DefaultDataSource";
    private static final String RESOLVED_URL_ERROR_MESSAGE = "Request song url error";

    private static final String SCHEME_ASSET = "asset";
    private static final String SCHEME_CONTENT = "content";
    private static final String SCHEME_RTMP = "rtmp";
    private static final String SCHEME_UDP = "udp";
    private static final String SCHEME_DATA = DataSchemeDataSource.SCHEME_DATA;

    @SuppressWarnings("deprecation") // Detecting deprecated scheme.
    private static final String SCHEME_RAW = RawResourceDataSource.RAW_RESOURCE_SCHEME;

    private static final String SCHEME_ANDROID_RESOURCE = ContentResolver.SCHEME_ANDROID_RESOURCE;

    private final Context context;
    private final List<TransferListener> transferListeners;
    private final DataSource baseDataSource;

    // Lazily initialized.
    @Nullable
    private DataSource fileDataSource;
    @Nullable
    private DataSource assetDataSource;
    @Nullable
    private DataSource contentDataSource;
    @Nullable
    private DataSource rtmpDataSource;
    @Nullable
    private DataSource udpDataSource;
    @Nullable
    private DataSource dataSchemeDataSource;
    @Nullable
    private DataSource rawResourceDataSource;
    @Nullable
    private DataSource dataSource;
    @Nullable
    private File cacheTempFile;
    @Nullable
    private File cacheFinalFile;
    @Nullable
    private FileOutputStream cacheOutputStream;
    private long cacheExpectedLength = -1;
    private long cacheBytesRead = 0;
    private boolean cacheEof = false;

    /**
     * Constructs a new instance, optionally configured to follow cross-protocol redirects.
     *
     * @param context                     A context.
     * @param allowCrossProtocolRedirects Whether to allow cross-protocol redirects.
     */
    @UnstableApi
    public MusicDataSource(Context context, boolean allowCrossProtocolRedirects) {
        this(
                context,
                /* userAgent= */ null,
                DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS,
                DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS,
                allowCrossProtocolRedirects);
    }

    /**
     * Constructs a new instance, optionally configured to follow cross-protocol redirects.
     *
     * @param context                     A context.
     * @param userAgent                   The user agent that will be used when requesting remote data, or {@code null}
     *                                    to use the default user agent of the underlying platform.
     * @param allowCrossProtocolRedirects Whether cross-protocol redirects (i.e. redirects from HTTP
     *                                    to HTTPS and vice versa) are enabled when fetching remote data.
     */
    @UnstableApi
    public MusicDataSource(
            Context context, @Nullable String userAgent, boolean allowCrossProtocolRedirects) {
        this(
                context,
                userAgent,
                DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS,
                DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS,
                allowCrossProtocolRedirects);
    }

    /**
     * Constructs a new instance, optionally configured to follow cross-protocol redirects.
     *
     * @param context                     A context.
     * @param userAgent                   The user agent that will be used when requesting remote data, or {@code null}
     *                                    to use the default user agent of the underlying platform.
     * @param connectTimeoutMillis        The connection timeout that should be used when requesting remote
     *                                    data, in milliseconds. A timeout of zero is interpreted as an infinite timeout.
     * @param readTimeoutMillis           The read timeout that should be used when requesting remote data, in
     *                                    milliseconds. A timeout of zero is interpreted as an infinite timeout.
     * @param allowCrossProtocolRedirects Whether cross-protocol redirects (i.e. redirects from HTTP
     *                                    to HTTPS and vice versa) are enabled when fetching remote data.
     */
    @UnstableApi
    public MusicDataSource(
            Context context,
            @Nullable String userAgent,
            int connectTimeoutMillis,
            int readTimeoutMillis,
            boolean allowCrossProtocolRedirects) {
        this(
                context,
                new DefaultHttpDataSource.Factory()
                        .setUserAgent(userAgent)
                        .setConnectTimeoutMs(connectTimeoutMillis)
                        .setReadTimeoutMs(readTimeoutMillis)
                        .setAllowCrossProtocolRedirects(allowCrossProtocolRedirects)
                        .createDataSource());
    }

    /**
     * Constructs a new instance that delegates to a provided {@link DataSource} for URI schemes other
     * than file, asset and content.
     *
     * @param context        A context.
     * @param baseDataSource A {@link DataSource} to use for URI schemes other than file, asset and
     *                       content. This {@link DataSource} should normally support at least http(s).
     */
    @UnstableApi
    public MusicDataSource(Context context, DataSource baseDataSource) {
        this.context = context.getApplicationContext();
        this.baseDataSource = Assertions.checkNotNull(baseDataSource);
        transferListeners = new ArrayList<>();
    }

    @UnstableApi
    @Override
    public void addTransferListener(TransferListener transferListener) {
        Assertions.checkNotNull(transferListener);
        baseDataSource.addTransferListener(transferListener);
        transferListeners.add(transferListener);
        maybeAddListenerToDataSource(fileDataSource, transferListener);
        maybeAddListenerToDataSource(assetDataSource, transferListener);
        maybeAddListenerToDataSource(contentDataSource, transferListener);
        maybeAddListenerToDataSource(rtmpDataSource, transferListener);
        maybeAddListenerToDataSource(udpDataSource, transferListener);
        maybeAddListenerToDataSource(dataSchemeDataSource, transferListener);
        maybeAddListenerToDataSource(rawResourceDataSource, transferListener);
    }

    @UnstableApi
    @Override
    public long open(DataSpec dataSpec) throws IOException {
        Assertions.checkState(dataSource == null);
        // Choose the correct source for the scheme.
        String scheme = dataSpec.uri.getScheme();
        if (Util.isLocalFileUri(dataSpec.uri)) {
            String uriPath = dataSpec.uri.getPath();
            if (uriPath != null && uriPath.startsWith("/android_asset/")) {
                dataSource = getAssetDataSource();
            } else {
                dataSource = getFileDataSource();
            }
        } else if (SCHEME_ASSET.equals(scheme)) {
            dataSource = getAssetDataSource();
        } else if (SCHEME_CONTENT.equals(scheme)) {
            dataSource = getContentDataSource();
        } else if (SCHEME_RTMP.equals(scheme)) {
            dataSource = getRtmpDataSource();
        } else if (SCHEME_UDP.equals(scheme)) {
            dataSource = getUdpDataSource();
        } else if (SCHEME_DATA.equals(scheme)) {
            dataSource = getDataSchemeDataSource();
        } else if (SCHEME_RAW.equals(scheme) || SCHEME_ANDROID_RESOURCE.equals(scheme)) {
            dataSource = getRawResourceDataSource();
        } else if (SCHEME_NETEASE.equals(scheme)) {
            java.io.File cachedSong = MusicCacheManager.INSTANCE.getCachedSongFile(dataSpec.uri);
            if (cachedSong != null) {
                dataSource = getFileDataSource();
                DataSpec cachedDataSpec = dataSpec.buildUpon()
                        .setUri(Uri.fromFile(cachedSong))
                        .build();
                return dataSource.open(cachedDataSpec);
            }
            String playUrl = OnlineMusicUriFetcher.INSTANCE.fetchPlayUrl(dataSpec.uri);
            if (playUrl == null || playUrl.length() == 0) {
                ThirdPartySourceDebugLogger.INSTANCE.log(
                        "player_resolved_url_empty",
                        Collections.singletonMap("sourceUri", dataSpec.uri.toString())
                );
                throw new IOException(RESOLVED_URL_ERROR_MESSAGE);
            }
            dataSource = baseDataSource;
            Uri realUri = Uri.parse(playUrl);
            Map<String, String> headers = buildHeadersForResolvedUrl(realUri, dataSpec.httpRequestHeaders);
            ThirdPartySourceDebugLogger.INSTANCE.logUrl(
                    "player_open_start",
                    playUrl,
                    mapOf(
                            "songId", dataSpec.uri.getQueryParameter("id"),
                            "position", dataSpec.position,
                            "length", dataSpec.length,
                            "headerNames", new ArrayList<>(headers.keySet()),
                            "neteaseCdnHeadersApplied", isNeteaseCdn(realUri)
                    )
            );
            DataSpec realDataSpec = dataSpec.buildUpon()
                    .setUri(realUri)
                    .setHttpRequestHeaders(headers)
                    .build();
            try {
                long result = dataSource.open(realDataSpec);
                startSongCache(dataSpec, result);
                ThirdPartySourceDebugLogger.INSTANCE.log(
                        "player_open_success",
                        mapOf(
                                "songId", dataSpec.uri.getQueryParameter("id"),
                                "bytesToRead", result
                        )
                );
                return result;
            } catch (IOException e) {
                ThirdPartySourceDebugLogger.INSTANCE.logUrl(
                        "player_open_failed",
                        playUrl,
                        mapOf(
                                "songId", dataSpec.uri.getQueryParameter("id"),
                                "errorType", e.getClass().getSimpleName(),
                                "errorMessage", e.getMessage()
                        )
                );
                throw new IOException("Open resolved song url failed: " + safeHost(realUri) + " / " + e.getMessage(), e);
            }
        } else {
            dataSource = baseDataSource;
        }
        // Open the source and return.
        return dataSource.open(dataSpec);
    }

    @UnstableApi
    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int read = Assertions.checkNotNull(dataSource).read(buffer, offset, length);
        if (read > 0) {
            cacheBytesRead += read;
            if (cacheOutputStream != null) {
                try {
                    cacheOutputStream.write(buffer, offset, read);
                } catch (IOException e) {
                    resetSongCache();
                }
            }
        } else if (read < 0) {
            cacheEof = true;
        }
        return read;
    }

    @UnstableApi
    @Override
    @Nullable
    public Uri getUri() {
        return dataSource == null ? null : dataSource.getUri();
    }

    @UnstableApi
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return dataSource == null ? Collections.emptyMap() : dataSource.getResponseHeaders();
    }

    @UnstableApi
    @Override
    public void close() throws IOException {
        if (dataSource != null) {
            try {
                dataSource.close();
            } finally {
                finishSongCache();
                dataSource = null;
            }
        }
    }

    /** 边播边缓存：避免后台再完整下载一遍造成双倍流量与耗电。 */
    private void startSongCache(DataSpec dataSpec, long expectedLength) {
        resetSongCache();
        if (dataSpec.position != 0 || expectedLength == 0) return;
        File temp = MusicCacheManager.INSTANCE.getSongTempFile(dataSpec.uri);
        File target = MusicCacheManager.INSTANCE.getSongFinalFile(dataSpec.uri);
        if (temp == null || target == null) return;
        if (target.exists() && target.length() > 0) return;
        try {
            if (temp.exists()) {
                temp.delete();
            }
            cacheOutputStream = new FileOutputStream(temp);
            cacheTempFile = temp;
            cacheFinalFile = target;
            cacheExpectedLength = expectedLength;
            cacheBytesRead = 0;
            cacheEof = false;
        } catch (IOException e) {
            resetSongCache();
        }
    }

    private void finishSongCache() {
        boolean complete = cacheEof
                || (cacheExpectedLength >= 0 && cacheBytesRead >= cacheExpectedLength);
        if (cacheOutputStream != null) {
            try {
                cacheOutputStream.close();
            } catch (IOException ignored) {
            }
            cacheOutputStream = null;
        }
        if (cacheTempFile != null) {
            if (complete && cacheTempFile.length() > 0 && cacheFinalFile != null) {
                if (cacheFinalFile.exists()) {
                    cacheFinalFile.delete();
                }
                if (cacheTempFile.renameTo(cacheFinalFile)) {
                    MusicCacheManager.INSTANCE.trimToLimit();
                } else {
                    cacheTempFile.delete();
                }
            } else {
                cacheTempFile.delete();
            }
        }
        cacheTempFile = null;
        cacheFinalFile = null;
        cacheExpectedLength = -1;
        cacheBytesRead = 0;
        cacheEof = false;
    }

    private void resetSongCache() {
        if (cacheOutputStream != null) {
            try {
                cacheOutputStream.close();
            } catch (IOException ignored) {
            }
            cacheOutputStream = null;
        }
        if (cacheTempFile != null && cacheTempFile.exists()) {
            cacheTempFile.delete();
        }
        cacheTempFile = null;
        cacheFinalFile = null;
        cacheExpectedLength = -1;
        cacheBytesRead = 0;
        cacheEof = false;
    }

    private DataSource getUdpDataSource() {
        if (udpDataSource == null) {
            udpDataSource = new UdpDataSource();
            addListenersToDataSource(udpDataSource);
        }
        return udpDataSource;
    }

    private DataSource getFileDataSource() {
        if (fileDataSource == null) {
            fileDataSource = new FileDataSource();
            addListenersToDataSource(fileDataSource);
        }
        return fileDataSource;
    }

    private DataSource getAssetDataSource() {
        if (assetDataSource == null) {
            assetDataSource = new AssetDataSource(context);
            addListenersToDataSource(assetDataSource);
        }
        return assetDataSource;
    }

    private DataSource getContentDataSource() {
        if (contentDataSource == null) {
            contentDataSource = new ContentDataSource(context);
            addListenersToDataSource(contentDataSource);
        }
        return contentDataSource;
    }

    private DataSource getRtmpDataSource() {
        if (rtmpDataSource == null) {
            try {
                Class<?> clazz = Class.forName("androidx.media3.datasource.rtmp.RtmpDataSource");
                rtmpDataSource = (DataSource) clazz.getConstructor().newInstance();
                addListenersToDataSource(rtmpDataSource);
            } catch (ClassNotFoundException e) {
                // Expected if the app was built without the RTMP extension.
                Log.w(TAG, "Attempting to play RTMP stream without depending on the RTMP extension");
            } catch (Exception e) {
                // The RTMP extension is present, but instantiation failed.
                throw new RuntimeException("Error instantiating RTMP extension", e);
            }
            if (rtmpDataSource == null) {
                rtmpDataSource = baseDataSource;
            }
        }
        return rtmpDataSource;
    }

    private DataSource getDataSchemeDataSource() {
        if (dataSchemeDataSource == null) {
            dataSchemeDataSource = new DataSchemeDataSource();
            addListenersToDataSource(dataSchemeDataSource);
        }
        return dataSchemeDataSource;
    }

    private DataSource getRawResourceDataSource() {
        if (rawResourceDataSource == null) {
            rawResourceDataSource = new RawResourceDataSource(context);
            addListenersToDataSource(rawResourceDataSource);
        }
        return rawResourceDataSource;
    }

    private void addListenersToDataSource(DataSource dataSource) {
        for (int i = 0; i < transferListeners.size(); i++) {
            dataSource.addTransferListener(transferListeners.get(i));
        }
    }

    private Map<String, String> buildHeadersForResolvedUrl(Uri uri, Map<String, String> originalHeaders) {
        HashMap<String, String> headers = new HashMap<>(originalHeaders);
        if (isNeteaseCdn(uri)) {
            headers.put("User-Agent", NeteaseHeaders.INSTANCE.getUserAgent());
            headers.put("Referer", "https://music.163.com/");
            headers.put("Origin", "https://music.163.com");
            headers.put("Accept", "*/*");
            if (!MusicCacheManager.INSTANCE.isMusicCacheAllowed()) {
                headers.put("Cache-Control", "no-store");
            }
        }
        return headers;
    }

    private boolean isNeteaseCdn(Uri uri) {
        String host = uri.getHost();
        return host != null && host.endsWith("music.126.net");
    }

    private Map<String, Object> mapOf(Object... values) {
        HashMap<String, Object> map = new HashMap<>();
        for (int i = 0; i + 1 < values.length; i += 2) {
            map.put(String.valueOf(values[i]), values[i + 1]);
        }
        return map;
    }

    private String safeHost(Uri uri) {
        String host = uri.getHost();
        return host == null ? "" : host;
    }

    private void maybeAddListenerToDataSource(
            @Nullable DataSource dataSource, TransferListener listener) {
        if (dataSource != null) {
            dataSource.addTransferListener(listener);
        }
    }
}

