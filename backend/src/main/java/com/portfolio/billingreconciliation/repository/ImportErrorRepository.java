package com.portfolio.billingreconciliation.repository;

import com.portfolio.billingreconciliation.domain.ImportErrorEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ImportErrorRepository extends JpaRepository<ImportErrorEntity, Long> {
    List<ImportErrorEntity> findTop100ByJobIdOrderByRowNumberAsc(Long jobId);

    @Query(value = """
            select coalesce(column_name, 'unknown') as column_name, count(*) as error_count
            from import_errors
            group by coalesce(column_name, 'unknown')
            order by count(*) desc
            limit 5
            """, nativeQuery = true)
    List<Object[]> topErrorColumns();
}
