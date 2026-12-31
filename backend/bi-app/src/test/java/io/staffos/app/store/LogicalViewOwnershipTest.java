package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.staffos.app.store.LogicalViewService.LogicalViewRequest;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.LogicalView.ViewColumn;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class LogicalViewOwnershipTest {
    private static final List<ViewColumn> COLUMNS = List.of(new ViewColumn("dt", "DATE", "", true));

    /** 占用检查读到旧快照后，另一租户先登记了同名视图。发布时必须再核对一次，不能覆盖对方的定义。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aKeyClaimedMeanwhileByAnotherTenantIsNotOverwritten(boolean batch) {
        SemanticModel before = DemoModel.load(LocalDate.of(2026, 12, 15));
        var theirs =
                new LogicalView(
                        "shared_name",
                        "他人视图",
                        "",
                        "trade",
                        "warehouse",
                        "SELECT 1",
                        COLUMNS,
                        "eve",
                        1L);
        var latest =
                new InMemorySemanticRepository(
                        before.toBuilder()
                                .putLogicalView(theirs)
                                .own(Owned.LOGICAL_VIEW, theirs.key(), "other")
                                .build());
        SemanticRepository semantics = mock();
        when(semantics.current()).thenReturn(before);
        when(semantics.current(any())).thenReturn(before);
        when(semantics.update(any()))
                .thenAnswer(call -> {
                    UnaryOperator<SemanticModel.Builder> change = call.getArgument(0);
                    return latest.update(change);
                });
        var service =
                new LogicalViewService(
                        semantics,
                        mock(JdbcClient.class, RETURNS_DEEP_STUBS),
                        JsonMapper.builder().build());
        Scope sam = DemoModel.steward("sam");
        var mine =
                new LogicalViewRequest(
                        theirs.key(), "我的视图", "", "trade", "warehouse", "SELECT 2", COLUMNS, null);
        Consumer<LogicalViewRequest> save =
                batch ? r -> service.applyBatch(sam, List.of(r)) : r -> service.create(sam, r);

        assertThatThrownBy(() -> save.accept(mine))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("已被占用")
                .hasMessageNotContaining("other")
                .hasMessageNotContaining("他人视图");
        assertThat(latest.current().logicalView(theirs.key())).contains(theirs);
        assertThat(latest.current().owner(Owned.LOGICAL_VIEW, theirs.key())).contains("other");
    }
}
