package org.limesurvey.client.db;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A snapshot of one survey, ready to be written to the database. */
public final class SurveyData {
    public int surveyId;
    public String title;
    public boolean active;
    public LocalDateTime startDate;
    public LocalDateTime expires;
    public Integer surveyGroupId;
    public String baseLanguage;
    public final List<Group> groups = new ArrayList<>();
    public final List<Question> questions = new ArrayList<>();
    public final List<Response> responses = new ArrayList<>();

    public static final class Group {
        public int groupId;
        public String title;
        public Integer order;
    }

    public static final class Question {
        public int questionId;
        public Integer groupId;
        public Integer parentId;
        public String code;
        public String type;
        public String text;
        public String mandatory;
        public Integer order;
    }

    public static final class Response {
        public long responseId;
        public LocalDateTime submitDate;
        public Integer lastPage;
        public String startLanguage;
        public boolean completed;
        public String rawJson;
        public final List<Answer> answers = new ArrayList<>();
    }

    public static final class Answer {
        public String fieldCode;
        public Integer questionId;
        public String value;
    }

    /** Counts used for progress reporting. */
    public Map<String, Integer> counts() {
        int answers = 0;
        for (Response response : responses) {
            answers += response.answers.size();
        }
        return Map.of("groups", groups.size(), "questions", questions.size(),
                "responses", responses.size(), "answers", answers);
    }
}
