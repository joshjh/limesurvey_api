package org.limesurvey.client;

import java.util.List;
import java.util.Map;

/** Optional parameters for LimeSurvey response exports. */
public class ExportOptions {
    public String language;
    public String completionStatus = "all";
    public String headingType = "code";
    public String responseType = "short";
    public Integer fromResponseId;
    public Integer toResponseId;
    public List<String> fields;
    public Map<String, Object> additionalOptions;
}
