package com.kadambini.finance_tracker.categories;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

interface CategoryRepository extends JpaRepository<Category, Long> {
    @Query("select c from Category c where (c.userId = :user or c.userId is null) and (:type is null or c.type = :type)")
    Page<Category> visible(long user, CategoryService.Kind type, Pageable page);

    @Query("select c from Category c where c.id in :ids and (c.userId = :user or c.userId is null)")
    List<Category> visibleByIds(long user, Collection<Long> ids);
}
