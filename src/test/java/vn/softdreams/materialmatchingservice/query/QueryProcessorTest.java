package vn.softdreams.materialmatchingservice.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class QueryProcessorTest {
    @Test
    void extractsAttributesBeforeLexicalNormalizationRemovesModelSeparators() {
        AliasExpander aliasExpander = mock(AliasExpander.class);
        when(aliasExpander.expand(any(String.class), any(UUID.class))).thenAnswer(call -> call.getArgument(0));
        QueryProcessor processor = new QueryProcessor();
        ReflectionTestUtils.setField(processor, "queryNormalizer", new QueryNormalizer());
        ReflectionTestUtils.setField(processor, "aliasExpander", aliasExpander);
        ReflectionTestUtils.setField(processor, "unitNormalizer", new UnitNormalizer());
        ReflectionTestUtils.setField(processor, "attributeExtractor", new AttributeExtractor());

        QueryFeatures features = processor.process("But gel TP-GEL039 tim", UUID.randomUUID());

        assertThat(features.getAttributes().getModelCodes()).containsExactly("TP-GEL039");
        assertThat(features.getRetrievalText()).contains("tp gel039");
    }
}
