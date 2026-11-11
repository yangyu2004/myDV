.class Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;
.super Ljava/lang/Object;
.source "VideoPreloadHelper.java"

# interfaces
.implements Ljava/lang/Runnable;


# annotations
.annotation system Ldalvik/annotation/EnclosingMethod;
    value = Lcom/github/mytv/dv/helper/VideoPreloadHelper;->preload(Ljava/lang/String;)V
.end annotation

.annotation system Ldalvik/annotation/InnerClass;
    accessFlags = 0x0
    name = null
.end annotation


# instance fields
.field volatile mCanceled:Z

.field volatile mFuture:Ljava/util/concurrent/Future;
    .annotation system Ldalvik/annotation/Signature;
        value = {
            "Ljava/util/concurrent/Future<",
            "*>;"
        }
    .end annotation
.end field

.field volatile mWriter:Landroidx/media3/datasource/cache/CacheWriter;

.field final synthetic val$context:Landroid/content/Context;

.field final synthetic val$url:Ljava/lang/String;


# direct methods
.method constructor <init>()V
    .locals 1

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    const/4 v0, 0x0

    iput-object v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$url:Ljava/lang/String;

    iput-object v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$context:Landroid/content/Context;

    return-void
.end method

.method constructor <init>(Landroid/content/Context;)V
    .locals 1

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    const/4 v0, 0x0

    iput-object v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$url:Ljava/lang/String;

    iput-object p1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$context:Landroid/content/Context;

    return-void
.end method

.method constructor <init>(Ljava/lang/String;)V
    .locals 1

    iput-object p1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$url:Ljava/lang/String;

    const/4 v0, 0x0

    iput-object v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$context:Landroid/content/Context;

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method


# virtual methods
.method cancelTask()V
    .locals 2

    const/4 v0, 0x1

    iput-boolean v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    iget-object v1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mWriter:Landroidx/media3/datasource/cache/CacheWriter;

    if-eqz v1, :cond_no_writer

    :try_start_0
    invoke-virtual {v1}, Landroidx/media3/datasource/cache/CacheWriter;->cancel()V
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :catchall_0
    :cond_no_writer
    iget-object v1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mFuture:Ljava/util/concurrent/Future;

    if-eqz v1, :cond_end

    :try_start_1
    invoke-interface {v1, v0}, Ljava/util/concurrent/Future;->cancel(Z)Z
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_1

    :catchall_1
    :cond_end
    return-void
.end method

.method public run()V
    .locals 8

    iget-object v0, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$context:Landroid/content/Context;

    if-eqz v0, :cond_check_pending

    invoke-static {v0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->initCache(Landroid/content/Context;)V

    return-void

    :cond_check_pending
    iget-object v3, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->val$url:Ljava/lang/String;

    if-nez v3, :cond_run_preload

    invoke-static {}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->runPendingPreload()V

    return-void

    :cond_run_preload
    const-string v0, "VideoPreloadHelper"

    :try_start_0
    iget-boolean v1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    if-eqz v1, :cond_not_canceled

    goto :goto_3

    :cond_not_canceled
    invoke-static {v3}, Landroid/net/Uri;->parse(Ljava/lang/String;)Landroid/net/Uri;

    move-result-object v1

    invoke-static {}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->access$000()Landroidx/media3/datasource/cache/SimpleCache;

    move-result-object v2

    if-nez v2, :cond_check_cached

    goto :goto_3

    :cond_check_cached
    const-wide/16 v4, 0x0

    const-wide/32 v6, 0x80000

    invoke-virtual/range {v2 .. v7}, Landroidx/media3/datasource/cache/SimpleCache;->isCached(Ljava/lang/String;JJ)Z

    move-result v2

    if-eqz v2, :cond_1

    invoke-static {v3}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->markCompleted(Ljava/lang/String;)V

    const-string v1, "Already cached"

    invoke-static {v0, v1}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I

    goto :goto_3

    :cond_1
    invoke-static {}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->access$100()Landroidx/media3/datasource/cache/CacheDataSource$Factory;

    move-result-object v2

    if-nez v2, :cond_has_factory

    goto :goto_3

    :cond_has_factory
    const-string v4, "Preload START"

    invoke-static {v0, v4}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I

    new-instance v4, Landroidx/media3/datasource/DataSpec$Builder;

    invoke-direct {v4}, Landroidx/media3/datasource/DataSpec$Builder;-><init>()V

    invoke-virtual {v4, v1}, Landroidx/media3/datasource/DataSpec$Builder;->setUri(Landroid/net/Uri;)Landroidx/media3/datasource/DataSpec$Builder;

    move-result-object v1

    const-wide/32 v5, 0x200000

    invoke-virtual {v1, v5, v6}, Landroidx/media3/datasource/DataSpec$Builder;->setLength(J)Landroidx/media3/datasource/DataSpec$Builder;

    move-result-object v1

    const/4 v4, 0x4

    invoke-virtual {v1, v4}, Landroidx/media3/datasource/DataSpec$Builder;->setFlags(I)Landroidx/media3/datasource/DataSpec$Builder;

    move-result-object v1

    invoke-virtual {v1}, Landroidx/media3/datasource/DataSpec$Builder;->build()Landroidx/media3/datasource/DataSpec;

    move-result-object v1

    invoke-virtual {v2}, Landroidx/media3/datasource/cache/CacheDataSource$Factory;->createDataSource()Landroidx/media3/datasource/cache/CacheDataSource;

    move-result-object v2

    new-instance v5, Landroidx/media3/datasource/cache/CacheWriter;

    const/4 v6, 0x0

    invoke-direct {v5, v2, v1, v6, v6}, Landroidx/media3/datasource/cache/CacheWriter;-><init>(Landroidx/media3/datasource/cache/CacheDataSource;Landroidx/media3/datasource/DataSpec;[BLandroidx/media3/datasource/cache/CacheWriter$ProgressListener;)V

    iput-object v5, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mWriter:Landroidx/media3/datasource/cache/CacheWriter;

    iget-boolean v1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    if-eqz v1, :cond_do_cache

    invoke-virtual {v5}, Landroidx/media3/datasource/cache/CacheWriter;->cancel()V

    goto :goto_3

    :cond_do_cache
    invoke-virtual {v5}, Landroidx/media3/datasource/cache/CacheWriter;->cache()V

    iget-boolean v1, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    if-nez v1, :goto_3

    invoke-static {v3}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->markCompleted(Ljava/lang/String;)V

    const-string v1, "Preload SUCCESS"

    invoke-static {v0, v1}, Landroid/util/Log;->i(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    goto :goto_3

    :catchall_0
    move-exception v1

    :try_start_1
    iget-boolean v2, p0, Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;->mCanceled:Z

    if-nez v2, :goto_3

    new-instance v2, Ljava/lang/StringBuilder;

    invoke-direct {v2}, Ljava/lang/StringBuilder;-><init>()V

    const-string v4, "Preload failed: "

    invoke-virtual {v2, v4}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v1}, Ljava/lang/Object;->getClass()Ljava/lang/Class;

    move-result-object v1

    invoke-virtual {v1}, Ljava/lang/Class;->getSimpleName()Ljava/lang/String;

    move-result-object v1

    invoke-virtual {v2, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;

    invoke-virtual {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;

    move-result-object v1

    invoke-static {v0, v1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I
    :try_end_1
    .catchall {:try_start_1 .. :try_end_1} :catchall_1

    :goto_3
    invoke-static {v3, p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->finishTask(Ljava/lang/String;Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;)V

    return-void

    :catchall_1
    move-exception v0

    invoke-static {v3, p0}, Lcom/github/mytv/dv/helper/VideoPreloadHelper;->finishTask(Ljava/lang/String;Lcom/github/mytv/dv/helper/VideoPreloadHelper$1;)V

    throw v0
.end method
