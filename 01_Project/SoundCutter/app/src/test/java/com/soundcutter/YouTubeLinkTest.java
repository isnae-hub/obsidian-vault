package com.soundcutter;

public class YouTubeLinkTest {
    static void eq(String want, String got) {
        if (!java.util.Objects.equals(want, got)) throw new AssertionError(want + " != " + got);
    }

    public static void main(String[] a) {
        eq("https://youtu.be/abc123?si=XyZ", YouTubeLink.find("이거 봐 https://youtu.be/abc123?si=XyZ 좋아"));
        eq("https://www.youtube.com/watch?v=abc&t=10", YouTubeLink.find("http://www.youtube.com/watch?v=abc&t=10"));
        eq("https://youtube.com/shorts/q1", YouTubeLink.find("youtube.com/shorts/q1"));
        eq("https://music.youtube.com/watch?v=z", YouTubeLink.find("https://music.youtube.com/watch?v=z"));
        eq(null, YouTubeLink.find("https://example.com/watch?v=abc"));
        eq(null, YouTubeLink.find("https://notyoutube.example/?u=1"));
        eq(null, YouTubeLink.find(null));
        eq("노래 \"제목\" 2", YouTubeLink.title("YouTube에서 \"노래 \"제목\" 2\" 보기"));
        eq("Song", YouTubeLink.title("Watch \"Song\" on YouTube"));
        eq("그냥 제목", YouTubeLink.title("그냥 제목"));
        eq(null, YouTubeLink.title("https://youtu.be/abc"));
        System.out.println("링크 시험 통과");
    }
}
