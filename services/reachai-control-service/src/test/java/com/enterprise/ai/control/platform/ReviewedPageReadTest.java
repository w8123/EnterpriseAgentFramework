package com.enterprise.ai.control.platform;

import com.enterprise.ai.common.page.ReviewedPageReadInput;
import com.enterprise.ai.common.page.TrustedPageDraftInputContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReviewedPageReadTest {
    @Test void enforcesReviewedBoundsAndCodesWithoutRelaxingDraftRules() throws Exception {
        var mapper = new ObjectMapper();
        var schema = mapper.readTree("""
            {"type":"object","properties":{
              "orderNo":{"type":"string","pattern":"^[0-9]{1,20}$"},
              "status":{"type":"integer","minimum":-3,"maximum":4,"enum":[0,1],"x-enumLabels":["待支付","已支付"]}
            },"additionalProperties":false}
            """);
        assertTrue(ReviewedPageReadInput.validSchema(schema));
        assertFalse(TrustedPageDraftInputContract.validSchema(schema));
        assertTrue(AssistantPageController.validArgs(schema, Map.of("status",0,"orderNo","123"),false));
        assertFalse(AssistantPageController.validArgs(schema, Map.of("status",2),false));
        assertFalse(AssistantPageController.validArgs(schema, Map.of("status","0"),false));
        assertFalse(AssistantPageController.validArgs(schema, Map.of("orderNo","1x"),false));
        var status = (ObjectNode) schema.at("/properties/status");
        status.put("maximum",0);
        assertFalse(ReviewedPageReadInput.validSchema(schema));
        assertFalse(AssistantPageController.validArgs(schema,Map.of("status",1),false));
        status.put("maximum",4);
        status.putArray("x-enumLabels").add("重复").add("重复");
        assertFalse(ReviewedPageReadInput.validSchema(schema));
        status.remove("x-enumLabels");
        ((ObjectNode)schema.at("/properties/orderNo")).put("pattern","^(a+)+$");
        assertFalse(ReviewedPageReadInput.validSchema(schema));
    }
}
