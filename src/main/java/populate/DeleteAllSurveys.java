package populate;

import com.fasterxml.jackson.databind.JsonNode;
import org.limesurvey.client.LimeSurveyException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Standalone destructive tool; it is not part of the read-only CLI. */
public final class DeleteAllSurveys {
    private DeleteAllSurveys() {
    }

    public static void main(String[] args) {
        try {
            if (args.length != 1 || !"--delete-all-surveys".equals(args[0])) {
                throw new IllegalArgumentException("Confirmation required: --delete-all-surveys");
            }
            try (PopulateRpc rpc = PopulateSurveys.connect(new String[0])) {
                deleteSurveys(rpc);
            }
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + PopulateSurveys.describe(e));
            PopulateSurveys.reportSuppressed(e);
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Error: request interrupted");
            PopulateSurveys.reportSuppressed(e);
            System.exit(1);
        }
    }

    private static void deleteSurveys(PopulateRpc rpc) throws IOException, InterruptedException {
        List<Integer> ids = listSurveyIds(rpc);
        System.out.println("Found " + ids.size() + " visible surveys to delete: " + ids);
        if (System.out.checkError()) {
            throw new IOException("Unable to write the survey list to standard output");
        }
        for (int id : ids) {
            try {
                JsonNode result = rpc.call("delete_survey", id);
                if (!result.isObject() || !"OK".equals(result.path("status").asText())) {
                    throw new LimeSurveyException("delete_survey returned an unexpected result");
                }
            } catch (IOException | InterruptedException | RuntimeException e) {
                System.err.println("Deletion of survey " + id + " failed or is uncertain; check LimeSurvey before rerunning.");
                throw e;
            }
            System.out.println("Delete requested for survey " + id);
            if (System.out.checkError()) {
                throw new IOException("Unable to write deletion progress; check LimeSurvey before rerunning");
            }
        }
        List<Integer> remaining = listSurveyIds(rpc);
        if (!remaining.isEmpty()) {
            throw new LimeSurveyException("Surveys remain visible after deletion: " + remaining
                    + "; they may include surveys created during the run");
        }
        System.out.println("No surveys remain visible to this account.");
        if (System.out.checkError()) {
            throw new IOException("Unable to write verification to standard output");
        }
    }

    private static List<Integer> listSurveyIds(PopulateRpc rpc) throws IOException, InterruptedException {
        JsonNode surveys;
        try {
            surveys = rpc.call("list_surveys", null, null);
        } catch (LimeSurveyException e) {
            if ("ERR_NO_DATA".equals(e.getErrorCode())) {
                return List.of();
            }
            throw e;
        }
        if (!surveys.isArray()) {
            throw new LimeSurveyException("list_surveys returned an invalid list");
        }
        List<Integer> ids = new ArrayList<>();
        Set<Integer> unique = new HashSet<>();
        for (JsonNode survey : surveys) {
            int id = PopulateSurveys.positiveId(survey.get("sid"), "survey ID");
            if (!unique.add(id)) {
                throw new LimeSurveyException("list_surveys returned duplicate survey IDs");
            }
            ids.add(id);
        }
        return ids;
    }
}
