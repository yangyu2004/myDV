.class public Lcom/github/mytv/dv/helper/VideoPreloadHelper;
.super Ljava/lang/Object;
.source "VideoPreloadHelper.java"


# static fields
.field private static final TAG:Ljava/lang/String; = "VideoPreloadHelper"

.field private static final sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/concurrent/ConcurrentHashMap<",
            "Ljava/lang/String;",
            "Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;",
            ">;"
        }
    .end annotation
.end field

.field private static volatile sCache:Landroidx/media3/datasource/cache/SimpleCache;

.field private static volatile sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

.field private static final sCompletedUrls:Ljava/util/Set;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/Set<",
            "Ljava/lang/String;",
            ">;"
        }
    .end annotation
.end field

.field private static final sExecutor:Ljava/util/concurrent/ExecutorService;

.field private static volatile sLastCount:I

.field private static volatile sLastIndex:I

.field private static volatile sLastList:Ljava/util/List;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/List<",
            "Lcom/github/mytv/dv/model/Aweme;",
            ">;"
        }
    .end annotation
.end field

.field private static volatile sPendingIndex:I

.field private static volatile sPendingList:Ljava/util/List;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/List<",
            "Lcom/github/mytv/dv/model/Aweme;",
            ">;"
        }
    .end annotation
.end field

.field private static final sPreloadingUrls:Ljava/util/Set;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/Set<",
            "Ljava/lang/String;",
            ">;"
        }
    .end annotation
.end field


# direct methods
.method static constructor <clinit>()V
    .locals 1

    const/4 v0, 0x2

    invoke-static {v0}, Ljava/util/concurrent/Executors;->newFixedThreadPool(I)Ljava/util/concurrent/ExecutorService;

    move-result-object v0

    sput-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sExecutor:Ljava/util/concurrent/ExecutorService;

    new-instance v0, Ljava/util/HashSet;

    invoke-direct {v0}, Ljava/util/HashSet;-><init>()V

    invoke-static {v0}, Ljava/util/Collections;->synchronizedSet(Ljava/util/Set;)Ljava/util/Set;

    move-result-object v0

    sput-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPreloadingUrls:Ljava/util/Set;

    new-instance v0, Ljava/util/concurrent/ConcurrentHashMap;

    invoke-direct {v0}, Ljava/util/concurrent/ConcurrentHashMap;-><init>()V

    sput-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;

    new-instance v0, Ljava/util/LinkedHashSet;

    invoke-direct {v0}, Ljava/util/LinkedHashSet;-><init>()V

    sput-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCompletedUrls:Ljava/util/Set;

    const/4 v0, -0x1

    sput v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastIndex:I

    sput v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastCount:I

    sput v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingIndex:I

    return-void
.end method

.method public constructor <init>()V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method static synthetic access$000()Landroidx/media3/datasource/cache/SimpleCache;
    .locals 1

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    return-object v0
.end method

.method static synthetic access$100()Landroidx/media3/datasource/cache/CacheDataSource$Factory;
    .locals 1

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    return-object v0
.end method

.method static synthetic access$200()Ljava/util/Set;
    .locals 1

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPreloadingUrls:Ljava/util/Set;

    return-object v0
.end method

.method static finishTask(Ljava/lang/String;Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;)V
    .locals 1

    if-eqz p0, :cond_end

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPreloadingUrls:Ljava/util/Set;

    invoke-interface {v0, p0}, Ljava/util/Set;->remove(Ljava/lang/Object;)Z

    if-eqz p1, :cond_end

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;

    invoke-virtual {v0, p0, p1}, Ljava/util/concurrent/ConcurrentHashMap;->remove(Ljava/lang/Object;Ljava/lang/Object;)Z

    :cond_end
    return-void
.end method

.method static markCompleted(Ljava/lang/String;)V
    .locals 3

    if-nez p0, :cond_ok

    return-void

    :cond_ok
    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCompletedUrls:Ljava/util/Set;

    monitor-enter v0

    :try_start_0
    invoke-interface {v0, p0}, Ljava/util/Set;->remove(Ljava/lang/Object;)Z

    invoke-interface {v0}, Ljava/util/Set;->size()I

    move-result v1

    const/16 v2, 0x80

    if-lt v1, v2, :cond_add

    invoke-interface {v0}, Ljava/util/Set;->iterator()Ljava/util/Iterator;

    move-result-object v1

    invoke-interface {v1}, Ljava/util/Iterator;->hasNext()Z

    move-result v2

    if-eqz v2, :cond_add

    invoke-interface {v1}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    invoke-interface {v1}, Ljava/util/Iterator;->remove()V

    :cond_add
    invoke-interface {v0, p0}, Ljava/util/Set;->add(Ljava/lang/Object;)Z
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    monitor-exit v0

    return-void

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method

.method private static isCompleted(Ljava/lang/String;)Z
    .locals 1

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCompletedUrls:Ljava/util/Set;

    monitor-enter v0

    :try_start_0
    invoke-interface {v0, p0}, Ljava/util/Set;->contains(Ljava/lang/Object;)Z

    move-result p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    monitor-exit v0

    return p0

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method

.method private static cancelOutOfWindowTasks(Ljava/util/Set;)V
    .locals 4
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(",
            "Ljava/util/Set<",
            "Ljava/lang/String;",
            ">;)V"
        }
    .end annotation

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;

    invoke-virtual {v0}, Ljava/util/concurrent/ConcurrentHashMap;->entrySet()Ljava/util/Set;

    move-result-object v0

    invoke-interface {v0}, Ljava/util/Set;->iterator()Ljava/util/Iterator;

    move-result-object v0

    :cond_loop
    :goto_0
    invoke-interface {v0}, Ljava/util/Iterator;->hasNext()Z

    move-result v1

    if-eqz v1, :cond_end

    invoke-interface {v0}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    move-result-object v1

    check-cast v1, Ljava/util/Map$Entry;

    invoke-interface {v1}, Ljava/util/Map$Entry;->getKey()Ljava/lang/Object;

    move-result-object v2

    check-cast v2, Ljava/lang/String;

    if-eqz p0, :cond_cancel

    invoke-interface {p0, v2}, Ljava/util/Set;->contains(Ljava/lang/Object;)Z

    move-result v3

    if-nez v3, :cond_loop

    :cond_cancel
    invoke-interface {v1}, Ljava/util/Map$Entry;->getValue()Ljava/lang/Object;

    move-result-object v1

    check-cast v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;

    sget-object v3, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;

    invoke-virtual {v3, v2, v1}, Ljava/util/concurrent/ConcurrentHashMap;->remove(Ljava/lang/Object;Ljava/lang/Object;)Z

    sget-object v3, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPreloadingUrls:Ljava/util/Set;

    invoke-interface {v3, v2}, Ljava/util/Set;->remove(Ljava/lang/Object;)Z

    if-eqz v1, :cond_loop

    invoke-virtual {v1}, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->cancelTask()V

    goto :goto_0

    :cond_end
    return-void
.end method

.method static runPendingPreload()V
    .locals 3

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingList:Ljava/util/List;

    sget v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingIndex:I

    const/4 v2, 0x0

    sput-object v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingList:Ljava/util/List;

    const/4 v2, -0x1

    sput v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingIndex:I

    if-eqz v0, :cond_end

    if-ltz v1, :cond_end

    invoke-static {v0, v1}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->preloadNext(Ljava/util/List;I)V

    :cond_end
    return-void
.end method

.method public static initCacheAsync(Landroid/content/Context;)V
    .locals 2

    if-eqz p0, :cond_end

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    if-eqz v0, :cond_dispatch

    return-void

    :cond_dispatch
    :try_start_0
    invoke-virtual {p0}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;

    move-result-object v0

    if-eqz v0, :cond_use_ctx

    move-object p0, v0

    :cond_use_ctx
    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sExecutor:Ljava/util/concurrent/ExecutorService;

    new-instance v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;

    invoke-direct {v1, p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;-><init>(Landroid/content/Context;)V

    invoke-interface {v0, v1}, Ljava/util/concurrent/ExecutorService;->execute(Ljava/lang/Runnable;)V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :catchall_0
    :cond_end
    return-void
.end method

.method public static declared-synchronized getCacheDataSourceFactory(Landroid/content/Context;Landroidx/media3/datasource/DataSource$Factory;)Landroidx/media3/datasource/DataSource$Factory;
    .locals 1

    const-class v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;

    monitor-enter v0

    :try_start_0
    invoke-static {p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->initCache(Landroid/content/Context;)V

    invoke-static {p1}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->getCacheDataSourceFactory(Landroidx/media3/datasource/DataSource$Factory;)Landroidx/media3/datasource/DataSource$Factory;

    move-result-object p0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    monitor-exit v0

    return-object p0

    :catchall_0
    move-exception p0

    monitor-exit v0

    throw p0
.end method

.method public static getCacheDataSourceFactory(Landroidx/media3/datasource/DataSource$Factory;)Landroidx/media3/datasource/DataSource$Factory;
    .locals 4

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    if-eqz v0, :cond_enter_sync

    return-object v0

    :cond_enter_sync
    const-class v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;

    monitor-enter v0

    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    if-eqz v1, :cond_check_cache

    monitor-exit v0

    return-object v1

    :cond_check_cache
    :try_start_0
    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    if-nez v1, :cond_0

    sget-object v1, Lo5/d0;->c:Landroid/content/Context;

    if-eqz v1, :cond_no_cache

    invoke-static {v1}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->initCache(Landroid/content/Context;)V

    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    if-nez v1, :cond_0

    :cond_no_cache
    const-string v1, "VideoPreloadHelper"

    const-string v2, "Cache not available, falling back to upstreamFactory"

    invoke-static {v1, v2}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    monitor-exit v0

    return-object p0

    :cond_0
    :try_start_1
    new-instance v1, Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    invoke-direct {v1}, Landroidx/media3/datasource/cache/CacheDataSource$Factory;-><init>()V

    sget-object v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    invoke-virtual {v1, v2}, Landroidx/media3/datasource/cache/CacheDataSource$Factory;->setCache(Landroidx/media3/datasource/cache/Cache;)Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    invoke-virtual {v1, p0}, Landroidx/media3/datasource/cache/CacheDataSource$Factory;->setUpstreamDataSourceFactory(Landroidx/media3/datasource/DataSource$Factory;)Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    const/4 v2, 0x3

    invoke-virtual {v1, v2}, Landroidx/media3/datasource/cache/CacheDataSource$Factory;->setFlags(I)Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    sput-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    const-string v2, "VideoPreloadHelper"

    const-string v3, "CacheDataSource.Factory created successfully"

    invoke-static {v2, v3}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    sget-object v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingList:Ljava/util/List;

    if-eqz v2, :cond_done_factory

    sget-object v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sExecutor:Ljava/util/concurrent/ExecutorService;

    new-instance v3, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;

    invoke-direct {v3}, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;-><init>()V

    invoke-interface {v2, v3}, Ljava/util/concurrent/ExecutorService;->execute(Ljava/lang/Runnable;)V
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    :cond_done_factory
    monitor-exit v0

    return-object v1

    :catchall_0
    move-exception v1

    :try_start_2
    const-string v2, "VideoPreloadHelper"

    const-string v3, "Failed to create CacheDataSource.Factory"

    invoke-static {v2, v3, v1}, Landroid/util/Log;->e(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    monitor-exit v0

    return-object p0

    :catchall_1
    move-exception p0

    monitor-exit v0

    throw p0
.end method

.method private static selectUrlByQuality(Lcom/github/mytv/dv/model/Aweme;)Ljava/lang/String;
    .locals 8

    const/4 v1, 0x0
    if-nez p0, :cond_aweme
    return-object v1

    :cond_aweme
    invoke-virtual {p0}, Lcom/github/mytv/dv/model/Aweme;->getVideo()Lcom/github/mytv/dv/model/Video;

    move-result-object p0

    if-eqz p0, :cond_ret_null

    invoke-virtual {p0}, Lcom/github/mytv/dv/model/Video;->getBitRate()Ljava/util/List;

    move-result-object v2

    if-eqz v2, :use_default

    invoke-interface {v2}, Ljava/util/List;->isEmpty()Z

    move-result v3

    if-nez v3, :use_default

    invoke-static {}, Lo5/d0;->getVideoResolution()Ljava/lang/String;

    move-result-object v0

    const-string v3, "1080p"

    invoke-virtual {v0, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v3
    if-eqz v3, :chk_720

    const-string v0, "1080"
    goto :have_tag

    :chk_720
    const-string v3, "720p"

    invoke-virtual {v0, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v3
    if-eqz v3, :chk_480

    const-string v0, "720"
    goto :have_tag

    :chk_480
    const-string v3, "480p"

    invoke-virtual {v0, v3}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v3
    if-eqz v3, :tag_auto

    const-string v0, "480"
    goto :have_tag

    :tag_auto
    goto :use_default

    :have_tag
    invoke-interface {v2}, Ljava/util/List;->iterator()Ljava/util/Iterator;

    move-result-object v2

    :loop_bitrate
    invoke-interface {v2}, Ljava/util/Iterator;->hasNext()Z

    move-result v3
    if-eqz v3, :use_default

    invoke-interface {v2}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    move-result-object v3

    check-cast v3, Lcom/github/mytv/dv/model/BitRate;

    if-eqz v3, :loop_bitrate

    invoke-virtual {v3}, Lcom/github/mytv/dv/model/BitRate;->getGearName()Ljava/lang/String;

    move-result-object v4

    if-eqz v4, :loop_bitrate

    invoke-virtual {v4, v0}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z

    move-result v4
    if-eqz v4, :loop_bitrate

    invoke-virtual {v3}, Lcom/github/mytv/dv/model/BitRate;->getPlayAddr()Lcom/github/mytv/dv/model/PlayAddr;

    move-result-object v3

    if-eqz v3, :use_default

    invoke-virtual {v3}, Lcom/github/mytv/dv/model/PlayAddr;->getUrlList()Ljava/util/List;

    move-result-object v3

    if-eqz v3, :use_default

    invoke-interface {v3}, Ljava/util/List;->isEmpty()Z

    move-result v4
    if-nez v4, :use_default
    goto :have_urls

    :use_default
    invoke-virtual {p0}, Lcom/github/mytv/dv/model/Video;->getPlayAddr()Lcom/github/mytv/dv/model/PlayAddr;
    move-result-object v3
    if-eqz v3, :cond_ret_null
    invoke-virtual {v3}, Lcom/github/mytv/dv/model/PlayAddr;->getUrlList()Ljava/util/List;
    move-result-object v3
    if-eqz v3, :cond_ret_null
    invoke-interface {v3}, Ljava/util/List;->isEmpty()Z
    move-result v4
    if-nez v4, :cond_ret_null

    :have_urls
    invoke-interface {v3}, Ljava/util/List;->size()I

    move-result v5

    const/4 v6, 0x0

    :loop_pick
    if-ge v6, v5, :pick_first

    invoke-interface {v3, v6}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Ljava/lang/String;

    add-int/lit8 v6, v6, 0x1

    if-eqz v4, :loop_pick

    const-string v7, "douyin.com"

    invoke-virtual {v4, v7}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z

    move-result v7
    if-eqz v7, :loop_pick

    const-string v7, "douyinvod"

    invoke-virtual {v4, v7}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z

    move-result v7
    if-nez v7, :loop_pick

    return-object v4

    :pick_first
    const/4 v6, 0x0

    :loop_fallback
    if-ge v6, v5, :cond_ret_null

    invoke-interface {v3, v6}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Ljava/lang/String;

    add-int/lit8 v6, v6, 0x1

    if-eqz v4, :loop_fallback

    return-object v4

    :cond_ret_null
    return-object v1
.end method

.method public static getPlayUrl(Lcom/github/mytv/dv/model/Aweme;)Ljava/lang/String;
    .locals 1

    :try_start_0
    invoke-static {p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->selectUrlByQuality(Lcom/github/mytv/dv/model/Aweme;)Ljava/lang/String;
    move-result-object v0
    :try_end_0
    .catch Ljava/lang/Exception; {:try_start_0 .. :try_end_0} :catch_0
    return-object v0

    :catch_0
    move-exception v0
    const/4 v0, 0x0
    return-object v0
.end method

.method public static initCache(Landroid/content/Context;)V
    .locals 4

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    if-nez v0, :cond_fast_done

    if-nez p0, :cond_enter_sync

    :cond_fast_done
    return-void

    :cond_enter_sync
    const-class v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;

    monitor-enter v0

    :try_start_0
    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_1

    if-nez v1, :cond_2

    :try_start_1
    invoke-virtual {p0}, Landroid/content/Context;->getApplicationContext()Landroid/content/Context;

    move-result-object v1

    if-eqz v1, :cond_0

    move-object p0, v1

    :cond_0
    new-instance v1, Ljava/io/File;

    invoke-virtual {p0}, Landroid/content/Context;->getCacheDir()Ljava/io/File;

    move-result-object p0

    const-string v2, "media_cache"

    invoke-direct {v1, p0, v2}, Ljava/io/File;-><init>(Ljava/io/File;Ljava/lang/String;)V

    invoke-virtual {v1}, Ljava/io/File;->exists()Z

    move-result p0

    if-nez p0, :cond_1

    invoke-virtual {v1}, Ljava/io/File;->mkdirs()Z

    :cond_1
    new-instance p0, Landroidx/media3/datasource/cache/LeastRecentlyUsedCacheEvictor;

    const-wide/32 v2, 0xc800000

    invoke-direct {p0, v2, v3}, Landroidx/media3/datasource/cache/LeastRecentlyUsedCacheEvictor;-><init>(J)V

    new-instance v2, Landroidx/media3/datasource/cache/SimpleCache;

    invoke-direct {v2, v1, p0}, Landroidx/media3/datasource/cache/SimpleCache;-><init>(Ljava/io/File;Landroidx/media3/datasource/cache/CacheEvictor;)V

    sput-object v2, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    const-string p0, "VideoPreloadHelper"

    const-string v1, "SimpleCache initialized successfully"

    invoke-static {p0, v1}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_0

    goto :goto_0

    :catchall_0
    move-exception p0

    :try_start_2
    const-string v1, "VideoPreloadHelper"

    const-string v2, "Failed to initialize SimpleCache"

    invoke-static {v1, v2, p0}, Landroid/util/Log;->e(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    :try_end_2
    .catchall {:try_start_2 .. :try_end_2} :catchall_1

    :cond_2
    :goto_0
    monitor-exit v0

    return-void

    :catchall_1
    move-exception p0

    monitor-exit v0

    throw p0
.end method

.method public static preload(Ljava/lang/String;)V
    .locals 3

    if-eqz p0, :cond_end

    invoke-virtual {p0}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object p0

    invoke-virtual {p0}, Ljava/lang/String;->isEmpty()Z

    move-result v0

    if-nez v0, :cond_end

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCache:Landroidx/media3/datasource/cache/SimpleCache;

    if-eqz v0, :cond_end

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    if-nez v0, :cond_check_done

    return-void

    :cond_check_done
    invoke-static {p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->isCompleted(Ljava/lang/String;)Z

    move-result v0

    if-eqz v0, :cond_check_active

    return-void

    :cond_check_active
    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sActiveTasks:Ljava/util/concurrent/ConcurrentHashMap;

    invoke-virtual {v0, p0}, Ljava/util/concurrent/ConcurrentHashMap;->containsKey(Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :cond_submit

    return-void

    :cond_submit
    new-instance v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;

    invoke-direct {v1, p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;-><init>(Ljava/lang/String;)V

    invoke-virtual {v0, p0, v1}, Ljava/util/concurrent/ConcurrentHashMap;->putIfAbsent(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;

    move-result-object v0

    if-eqz v0, :cond_do_submit

    return-void

    :cond_do_submit
    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPreloadingUrls:Ljava/util/Set;

    invoke-interface {v0, p0}, Ljava/util/Set;->add(Ljava/lang/Object;)Z

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sExecutor:Ljava/util/concurrent/ExecutorService;

    invoke-interface {v0, v1}, Ljava/util/concurrent/ExecutorService;->submit(Ljava/lang/Runnable;)Ljava/util/concurrent/Future;

    move-result-object v0

    iput-object v0, v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mFuture:Ljava/util/concurrent/Future;

    iget-boolean p0, v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    if-eqz p0, :cond_end

    const/4 p0, 0x1

    invoke-interface {v0, p0}, Ljava/util/concurrent/Future;->cancel(Z)Z

    :cond_end
    return-void
.end method

.method public static preloadNext(Ljava/util/List;I)V
    .locals 6
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "(",
            "Ljava/util/List<",
            "Lcom/github/mytv/dv/model/Aweme;",
            ">;I)V"
        }
    .end annotation

    if-eqz p0, :cond_4

    if-ltz p1, :cond_4

    sget-object v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sCacheDataSourceFactory:Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    if-nez v0, :cond_0

    sput-object p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingList:Ljava/util/List;

    sput p1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingIndex:I

    return-void

    :cond_0
    const/4 v0, 0x3

    :try_start_0
    invoke-static {}, Lo5/d0;->getPreloadCount()I

    move-result v1
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    goto :goto_0

    :catchall_0
    move-exception v1

    const/4 v1, 0x3

    :goto_0
    if-gtz v1, :cond_1

    goto :goto_1

    :cond_1
    move v0, v1

    :goto_1
    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastList:Ljava/util/List;

    if-ne p0, v1, :cond_window_changed

    sget v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastIndex:I

    if-ne p1, v1, :cond_window_changed

    sget v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastCount:I

    if-ne v0, v1, :cond_window_changed

    return-void

    :cond_window_changed
    sput-object p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastList:Ljava/util/List;

    sput p1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastIndex:I

    sput v0, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sLastCount:I

    const/4 v1, 0x0

    sput-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingList:Ljava/util/List;

    const/4 v1, -0x1

    sput v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->sPendingIndex:I

    sget-object v1, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->TAG:Ljava/lang/String;

    new-instance v2, Ljava/lang/StringBuilder;

    invoke-direct {v2}, Ljava/lang/StringBuilder;-><init>()V

    const-string v3, "preloadNext count="

    invoke-virtual {v2, v3}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v2, v0}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;

    invoke-virtual {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v2

    invoke-static {v1, v2}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I

    new-instance v2, Ljava/util/LinkedHashSet;

    invoke-direct {v2}, Ljava/util/LinkedHashSet;-><init>()V

    invoke-interface {p0}, Ljava/util/List;->size()I

    move-result v1

    const/4 v3, 0x1

    :goto_2
    if-gt v3, v0, :cond_collect_done

    add-int v4, p1, v3

    if-ge v4, v1, :cond_2

    invoke-interface {p0, v4}, Ljava/util/List;->get(I)Ljava/lang/Object;

    move-result-object v4

    check-cast v4, Lcom/github/mytv/dv/model/Aweme;

    invoke-static {v4}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->getPlayUrl(Lcom/github/mytv/dv/model/Aweme;)Ljava/lang/String;

    move-result-object v4

    if-eqz v4, :cond_2

    invoke-virtual {v4}, Ljava/lang/String;->trim()Ljava/lang/String;

    move-result-object v4

    invoke-virtual {v4}, Ljava/lang/String;->isEmpty()Z

    move-result v5

    if-nez v5, :cond_2

    invoke-interface {v2, v4}, Ljava/util/Set;->add(Ljava/lang/Object;)Z

    :cond_2
    add-int/lit8 v3, v3, 0x1

    goto :goto_2

    :cond_collect_done
    invoke-static {v2}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->cancelOutOfWindowTasks(Ljava/util/Set;)V

    invoke-interface {v2}, Ljava/util/Set;->iterator()Ljava/util/Iterator;

    move-result-object p0

    :goto_submit
    invoke-interface {p0}, Ljava/util/Iterator;->hasNext()Z

    move-result p1

    if-eqz p1, :cond_4

    invoke-interface {p0}, Ljava/util/Iterator;->next()Ljava/lang/Object;

    move-result-object p1

    check-cast p1, Ljava/lang/String;

    invoke-static {p1}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->preload(Ljava/lang/String;)V

    goto :goto_submit

    :cond_4
    return-void
.end method
