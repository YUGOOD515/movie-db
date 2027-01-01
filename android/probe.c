#include <libavformat/avformat.h>
#include <libavutil/pixdesc.h>
#include <libavutil/time.h>

static int interrupt(void *deadline) {
    return av_gettime_relative() >= *(int64_t *)deadline;
}

static int open_and_probe(const char *url, int64_t deadline, int fast,
                          AVFormatContext **out_ctx, AVStream **out_video,
                          AVCodecParameters **out_audio) {
    AVFormatContext *ctx = avformat_alloc_context();
    if (!ctx) return AVERROR(ENOMEM);
    ctx->interrupt_callback = (AVIOInterruptCB){interrupt, &deadline};
    if (fast) {
        // 首次探测限定 1 MiB / 1s，高码率 4K 网盘视频不必多拉 10MB 即可拿到分辨率与 HDR 信息。
        ctx->probesize = 1024 * 1024;
        ctx->max_analyze_duration = 1000000;
    }
    AVDictionary *opts = NULL;
    av_dict_set(&opts, "user_agent", "MovieDB-Probe", 0);
    av_dict_set(&opts, "protocol_whitelist", "http,https,tcp,tls", 0);
    int rc = avformat_open_input(&ctx, url, NULL, &opts);
    av_dict_free(&opts);
    if (rc < 0) {
        avformat_close_input(&ctx);
        return rc;
    }
    rc = avformat_find_stream_info(ctx, NULL);
    if (rc < 0) {
        avformat_close_input(&ctx);
        return rc;
    }
    AVStream *video = NULL;
    AVCodecParameters *audio = NULL;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *s = ctx->streams[i];
        if (!video && s->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
            !(s->disposition & AV_DISPOSITION_ATTACHED_PIC)) video = s;
        if (!audio && s->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) audio = s->codecpar;
    }
    if (!video || video->codecpar->width <= 0 || video->codecpar->height <= 0) {
        avformat_close_input(&ctx);
        return AVERROR_STREAM_NOT_FOUND;
    }
    *out_ctx = ctx;
    *out_video = video;
    *out_audio = audio;
    return 0;
}

// Only FFmpeg's fixed enum names and numbers go into the result, never file metadata.
int movie_probe(const char *url, int timeout, char *output, size_t capacity) {
    if (avformat_version() != LIBAVFORMAT_VERSION_INT) return AVERROR(EINVAL);
    int64_t deadline = av_gettime_relative() + (int64_t)timeout * AV_TIME_BASE;
    AVFormatContext *ctx = NULL;
    AVStream *video = NULL;
    AVCodecParameters *audio = NULL;
    int rc = open_and_probe(url, deadline, 1, &ctx, &video, &audio);
    if (rc < 0 && av_gettime_relative() < deadline) {
        // 极少数封装头较深的文件回退到 FFmpeg 默认探测窗口。
        rc = open_and_probe(url, deadline, 0, &ctx, &video, &audio);
    }
    if (rc < 0) goto done;

    AVCodecParameters *v = video->codecpar;
    const char *side = "";
    for (int i = 0; i < v->nb_coded_side_data; i++) {
        if (v->coded_side_data[i].type == AV_PKT_DATA_DOVI_CONF) {
            side = "DOVI";
            break;
        }
        if (v->coded_side_data[i].type == AV_PKT_DATA_DYNAMIC_HDR10_PLUS) side = "SMPTE2094-40";
    }
    AVRational fps = av_guess_frame_rate(ctx, video, NULL);
    char layout[64] = "";
    if (audio && audio->ch_layout.order == AV_CHANNEL_ORDER_NATIVE)
        av_channel_layout_describe(&audio->ch_layout, layout, sizeof(layout));
    int length = snprintf(output, capacity,
        "{\"format\":{\"duration\":%.6f,\"size\":%" PRId64 ",\"bit_rate\":%" PRId64 ",\"format_name\":\"%s\"},"
        "\"streams\":[{\"codec_type\":\"video\",\"codec_name\":\"%s\",\"width\":%d,\"height\":%d,"
        "\"avg_frame_rate\":\"%d/%d\",\"pix_fmt\":\"%s\",\"color_transfer\":\"%s\","
        "\"side_data_list\":[{\"side_data_type\":\"%s\"}]},"
        "{\"codec_type\":\"audio\",\"codec_name\":\"%s\",\"channels\":%d,\"channel_layout\":\"%s\"}]}",
        ctx->duration == AV_NOPTS_VALUE ? 0.0 : ctx->duration / (double)AV_TIME_BASE,
        ctx->pb ? avio_size(ctx->pb) : (int64_t)-1, ctx->bit_rate, ctx->iformat->name,
        avcodec_get_name(v->codec_id), v->width, v->height, fps.num, fps.den,
        av_get_pix_fmt_name(v->format) ?: "", av_color_transfer_name(v->color_trc) ?: "", side,
        audio ? avcodec_get_name(audio->codec_id) : "", audio ? audio->ch_layout.nb_channels : 0, layout);
    rc = length < 0 || (size_t)length >= capacity ? AVERROR(ENOSPC) : 0;
done:
    avformat_close_input(&ctx);
    if (rc < 0) av_strerror(rc, output, capacity);
    return rc;
}
