package com.easyfinance.income.infrastructure.persistence;

import com.easyfinance.income.application.port.out.IncomeRepositoryPort;
import com.easyfinance.income.application.query.IncomeBasis;
import com.easyfinance.income.application.query.ListIncomesQuery;
import com.easyfinance.income.application.response.PageResponse;
import com.easyfinance.income.domain.model.Income;
import com.easyfinance.income.domain.model.IncomeStatus;
import com.easyfinance.income.infrastructure.mapper.IncomePersistenceMapper;
import com.easyfinance.income.infrastructure.persistence.jpa.IncomeJpaEntity;
import com.easyfinance.income.infrastructure.persistence.jpa.IncomeStatusJpa;
import com.easyfinance.income.infrastructure.persistence.jpa.SpringDataIncomeRepository;
import com.easyfinance.shared.domain.NotFoundException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;

import java.util.Locale;
import java.time.YearMonth;
import java.util.Optional;

@Repository
public class JpaIncomeRepositoryAdapter implements IncomeRepositoryPort {

    private final SpringDataIncomeRepository repository;
    private final IncomePersistenceMapper mapper = new IncomePersistenceMapper();

    public JpaIncomeRepositoryAdapter(SpringDataIncomeRepository repository) {
        this.repository = repository;
    }

    @Override
    public Income save(Income income) {
        IncomeJpaEntity entity = income.id() == null
                ? mapper.toEntity(income)
                : repository.findByAccountIdAndId(income.accountId(), income.id())
                .orElseThrow(() -> new NotFoundException("INCOME_NOT_FOUND", "Income was not found."));
        if (income.id() != null) {
            mapper.copyToEntity(income, entity);
        }
        return mapper.toDomain(repository.saveAndFlush(entity));
    }

    @Override
    public Optional<Income> findByAccountIdAndId(Long accountId, Long incomeId) {
        return repository.findByAccountIdAndId(accountId, incomeId).map(mapper::toDomain);
    }

    @Override
    public java.util.List<Income> findAllByAccountIdAndIdIn(Long accountId, java.util.Collection<Long> ids) {
        return repository.findAllByAccountIdAndIdIn(accountId, ids).stream().map(mapper::toDomain).toList();
    }

    @Override
    public java.util.List<Income> saveAll(Long accountId, java.util.List<Income> incomes) {
        var entities = repository.findAllByAccountIdAndIdIn(accountId, incomes.stream().map(Income::id).toList());
        var byId = new java.util.HashMap<Long, IncomeJpaEntity>();
        entities.forEach(e -> byId.put(e.getId(), e));
        for (Income income : incomes) {
            IncomeJpaEntity entity = byId.get(income.id());
            if (entity == null) throw new NotFoundException("INCOME_NOT_FOUND", "Income was not found.");
            mapper.copyToEntity(income, entity);
        }
        return repository.saveAllAndFlush(entities).stream().map(mapper::toDomain).toList();
    }

    @Override
    public PageResponse<Income> findAll(ListIncomesQuery query) {
        var page = repository.findAll(specification(query), PageRequest.of(query.pageQuery().page(), query.pageQuery().size(), IncomeSort.from(query.sort())));
        return new PageResponse<>(
                page.getContent().stream().map(mapper::toDomain).toList(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages()
        );
    }

    /**
     * Temporal semantics: {@code year[/month]} selects a FINANCIAL PERIOD (basis ASSIGNED: explicit label, or automatic by the window of that label, so both modes
     * follow the same effective period; basis RECEIVED: by received date inside the window). {@code from/to} WITHOUT year is a query by REAL (received) DATE, never by
     * period; combined with a year it further restricts the received date. Whole-period queries by window start are in the analytics endpoints.
     */
    private static Specification<IncomeJpaEntity> specification(ListIncomesQuery query) {
        return (root, criteriaQuery, builder) -> {
            var predicate = builder.equal(root.get("accountId"), query.accountId());
            IncomeStatus status = query.status() == null ? IncomeStatus.ACTIVE : query.status();
            predicate = builder.and(predicate, builder.equal(root.get("status"), IncomeStatusJpa.valueOf(status.name())));
            if (query.from() != null) {
                predicate = builder.and(predicate, builder.greaterThanOrEqualTo(root.get("incomeDate"), query.from()));
            }
            if (query.to() != null) {
                predicate = builder.and(predicate, builder.lessThanOrEqualTo(root.get("incomeDate"), query.to()));
            }
            if (query.year() != null) {
                // the date range of the period: the resolved window (cycle modes) or the legacy calendar month / year
                java.time.LocalDate rangeFrom;
                java.time.LocalDate rangeTo;
                if (query.windowFrom() != null && query.windowTo() != null) {
                    rangeFrom = query.windowFrom();
                    rangeTo = query.windowTo();
                } else if (query.month() == null) {
                    rangeFrom = YearMonth.of(query.year(), 1).atDay(1);
                    rangeTo = YearMonth.of(query.year(), 12).atEndOfMonth();
                } else {
                    YearMonth yearMonth = YearMonth.of(query.year(), query.month());
                    rangeFrom = yearMonth.atDay(1);
                    rangeTo = yearMonth.atEndOfMonth();
                }
                var byDate = builder.and(builder.greaterThanOrEqualTo(root.get("incomeDate"), rangeFrom), builder.lessThanOrEqualTo(root.get("incomeDate"), rangeTo));
                if (query.basis() == IncomeBasis.ASSIGNED) {
                    // automatic incomes are labelled (reception month + 1): label (Y,M) <-> received in the calendar month (Y,M-1); a whole year Y = labels Jan..Dec = Dec(Y-1)..Nov(Y)
                    java.time.LocalDate autoFrom = query.month() == null
                            ? YearMonth.of(query.year(), 1).minusMonths(1).atDay(1)
                            : com.easyfinance.income.domain.model.IncomePeriodRule.receptionMonthOf(YearMonth.of(query.year(), query.month())).atDay(1);
                    java.time.LocalDate autoTo = query.month() == null
                            ? YearMonth.of(query.year(), 12).minusMonths(1).atEndOfMonth()
                            : com.easyfinance.income.domain.model.IncomePeriodRule.receptionMonthOf(YearMonth.of(query.year(), query.month())).atEndOfMonth();
                    byDate = builder.and(builder.greaterThanOrEqualTo(root.get("incomeDate"), autoFrom), builder.lessThanOrEqualTo(root.get("incomeDate"), autoTo));
                    // CICLOS-01 F1: an income is in the period it was explicitly assigned to; otherwise (automatic) the one its date falls in. Never both.
                    var explicit = builder.equal(root.get("assignedPeriodYear"), query.year().shortValue());
                    if (query.month() != null) {
                        explicit = builder.and(explicit, builder.equal(root.get("assignedPeriodMonth"), query.month().shortValue()));
                    }
                    predicate = builder.and(predicate, builder.or(explicit, builder.and(builder.isNull(root.get("assignedPeriodYear")), byDate)));
                } else {
                    predicate = builder.and(predicate, byDate);
                }
            }
            if (query.categoryIds() != null) {
                predicate = builder.and(predicate, root.get("categoryId").in(query.categoryIds()));
            }
            if (query.participantId() != null) {
                predicate = builder.and(predicate, builder.equal(root.get("participantId"), query.participantId()));
            }
            if (query.search() != null) {
                predicate = builder.and(predicate, builder.like(builder.lower(root.get("description")), likePattern(query.search()), '\\'));
            }
            return predicate;
        };
    }

    private static String likePattern(String search) {
        return "%" + escapeLike(search.toLowerCase(Locale.ROOT)) + "%";
    }

    private static String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
