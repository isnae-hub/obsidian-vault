package com.soundcutter;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 공유받거나 붙여 넣은 글에서 유튜브 주소와 제목을 찾는다. */
final class YouTubeLink {
    private static final Pattern URL = Pattern.compile(
            "(?:https?://)?((?:(?:www|m|music)\\.)?youtube\\.com/(?:watch\\?|shorts/|live/|playlist\\?)[^\\s\"<>]+|youtu\\.be/[^\\s\"<>]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUOTED = Pattern.compile("[\"“'‘](.+)[\"”'’]");

    /** 유튜브 주소가 없으면 null. */
    static String find(CharSequence text) {
        if (text == null) return null;
        Matcher m = URL.matcher(text);
        return m.find() ? "https://" + m.group(1) : null;
    }

    /** 유튜브가 공유할 때 붙이는 'YouTube에서 "제목" 보기' 꼴에서 제목만 꺼낸다. */
    static String title(String subject) {
        if (subject == null) return null;
        Matcher m = QUOTED.matcher(subject);
        String t = (m.find() ? m.group(1) : subject).trim();
        return t.isEmpty() || find(t) != null ? null : t;
    }
}
