#include <libavformat/avformat.h>
#include <libavutil/pixdesc.h>
#include <libavutil/time.h>

static int interrupt(void *deadline) {
    return av_gettime_relative() >= *(int64_t *)deadline;
}

// Only FFmpeg's fixed enum names and numbers go into the result, never file metadata.
int movie_probe(const char *url, int timeout, char *output, size_t capacity) {
    if (avformat_version() != LIBAVFORMAT_VERSION_INT) return AVERROR(EINVAL);
    AVFormatContext *ctx = avformat_alloc_context();
    if (!ctx) return AVERROR(ENOMEM);
    int64_t deadline = av_gettime_relative() + (int64_t)timeout * AV_TIME_BASE;
    ctx->interrupt_callback = (AVIOInterruptCB){interrupt, &deadline};
    AVDictionary *opts = NULL;
    av_dict_set(&opts, "user_agent", "MovieDB-Probe", 0);
    av_dict_set(&opts, "protocol_whitelist", "http,https,tcp,tls", 0);
    int rc = avformat_open_input(&ctx, url, NULL, &opts);
    av_dict_free(&opts);
    if (rc < 0) goto done;
    rc = avformat_find_stream_info(ctx, NULL);
    if (rc < 0) goto done;

    AVStream *video = NULL;
    AVCodecParameters *audio = NULL;
    for (unsigned i = 0; i < ctx->nb_streams; i++) {
        AVStream *s = ctx->streams[i];
        if (!video && s->codecpar->codec_type == AVMEDIA_TYPE_VIDEO &&
            !(s->disposition & AV_DISPOSITION_ATTACHED_PIC)) video = s;
        if (!audio && s->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) audio = s->codecpar;
    }
    if (!video) {
        rc = AVERROR_STREAM_NOT_FOUND;
        goto done;
    }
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
