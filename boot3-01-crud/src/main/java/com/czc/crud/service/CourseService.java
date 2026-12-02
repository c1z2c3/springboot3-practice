package com.czc.crud.service;


import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.czc.crud.common.BusinessException;
import com.czc.crud.common.PageResult;
import com.czc.crud.dto.CourseCreateDTO;
import com.czc.crud.entity.Category;
import com.czc.crud.entity.Course;
import com.czc.crud.entity.Lesson;
import com.czc.crud.mapper.CategoryMapper;
import com.czc.crud.mapper.CourseMapper;
import com.czc.crud.common.ErrorCode;
import com.czc.crud.mapper.LessonMapper;
import com.czc.crud.vo.CourseDetailVO;
import com.czc.crud.vo.LessonVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;


import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;


import java.util.List;
@Slf4j
@Service
@RequiredArgsConstructor
public class CourseService {
    private static final String PAGE_KEY_PREFIX = "course:page:";
    private static final long PAGE_TTL_SECONDS = 300;
    private static final long EMPTY_TTL_SECONDS = 60;

    private final CourseMapper courseMapper;
    private final CategoryMapper categoryMapper;
    private final LessonMapper lessonMapper;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public Long create(CourseCreateDTO dto) {
        Course c = new Course();
        c.setCategoryId(dto.getCategoryId());
        c.setTitle(dto.getTitle());
        c.setPrice(dto.getPrice());
        c.setStatus(dto.getStatus());
        courseMapper.insert(c);
        evictPageCache();
        return c.getId();
    }

    public Course detail(Long id){
        Course c = courseMapper.selectById(id);
        if (c == null){
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return c;
    }

    @CacheEvict(cacheNames = "course:detail", key = "#id")
    public void update(Long id, CourseCreateDTO dto) {
        Course c = detail(id);
        c.setCategoryId(dto.getCategoryId());
        c.setTitle(dto.getTitle());
        c.setPrice(dto.getPrice());
        c.setStatus(dto.getStatus());
        courseMapper.updateById(c);
        evictPageCache();

    }

    @CacheEvict(cacheNames = "course:detail", key = "#id")
    public void delete(Long id){
        detail(id);
        courseMapper.deleteById(id);
        evictPageCache();
    }

    public PageResult<Course> page(int page, int size, Integer status, String keyword,
                                   String sortBy, String dir) {
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 50);
        String key = buildPageKey(safePage, safeSize, status, keyword, sortBy, dir);
        String cached = null;
        try {
            cached = redisTemplate.opsForValue().get(key);
        } catch (Exception e) {
            log.warn("Redis 读取失败，降级查库: {}", e.getMessage());
        }
        if (cached != null) {
            try {
                return objectMapper.readValue(cached, new TypeReference<PageResult<Course>>() {});
            } catch (Exception e) {
                log.warn("缓存反序列化失败，回查数据库: {}", e.getMessage());
            }
        }
        PageResult<Course> result = queryPage(safePage, safeSize, status, keyword, sortBy, dir);
        long ttl = result.getTotal() == 0
                ? EMPTY_TTL_SECONDS
                : PAGE_TTL_SECONDS + ThreadLocalRandom.current().nextInt(60);
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(result),
                    Duration.ofSeconds(ttl));
        } catch (Exception e) {
            log.warn("Redis 写入失败，忽略: {}", e.getMessage());
        }
        return result;
    }

    private PageResult<Course> queryPage(int page, int size, Integer status, String keyword,
                                         String sortBy, String dir) {
        LambdaQueryWrapper<Course> w = new LambdaQueryWrapper<Course>()
                .eq(status != null, Course::getStatus, status)
                .like(keyword != null && !keyword.isBlank(), Course::getTitle, keyword);
        boolean asc = "asc".equalsIgnoreCase(dir);
        switch (sortBy == null ? "" : sortBy) {
            case "price" -> w.orderBy(true, asc, Course::getPrice);
            case "id" -> w.orderBy(true, asc, Course::getId);
            default -> w.orderBy(true, asc, Course::getCreatedAt);
        }
        Page<Course> p = courseMapper.selectPage(new Page<>(page, size), w);
        return PageResult.of(p);
    }

    private String buildPageKey(int page, int size, Integer status, String keyword,
                                String sortBy, String dir) {
        String kw = (keyword == null || keyword.isBlank()) ? "-" : keyword.trim();
        return PAGE_KEY_PREFIX + page + ":" + size + ":"
                + (status == null ? "-" : status) + ":"
                + kw + ":"
                + (sortBy == null ? "created_at" : sortBy) + ":"
                + (dir == null ? "desc" : dir);
    }
    //

    @Cacheable(cacheNames = "course:detail", key = "#id", unless = "#result == null")
    public CourseDetailVO detailVo(Long id) {
        Course c = detail(id);

        Category category = categoryMapper.selectById(c.getCategoryId());

        List<Lesson> lessons = lessonMapper.selectList(
                new LambdaQueryWrapper<Lesson>()
                        .eq(Lesson::getCourseId, id)
                        .orderByAsc(Lesson::getSort));

        CourseDetailVO vo = new CourseDetailVO();
        vo.setId(id);
        vo.setTitle(c.getTitle());
        vo.setPrice(c.getPrice());
        vo.setStatus(c.getStatus());
        vo.setCreatedAt(c.getCreatedAt());
        vo.setCategoryName(category == null?"未分类":category.getName());
        vo.setLessons(lessons.stream().map(LessonVO::from).toList());

        return vo;
    }

    public List<LessonVO> lessons(Long courseId) {
        detail(courseId);
        List<Lesson> list = lessonMapper.selectList(
                new LambdaQueryWrapper<Lesson>()
                        .eq(Lesson::getCourseId, courseId)
                        .orderByAsc(Lesson::getSort));
        return list.stream().map(LessonVO::from).toList();
    }

    public LessonVO lesson(Long courseId, Long lessonId) {
        Lesson l = lessonMapper.selectById(lessonId);
        if (l == null || !courseId.equals(l.getCourseId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return LessonVO.from(l);
    }

    public CourseDetailVO detailVoByJoin(Long id) {
        CourseDetailVO vo = courseMapper.selectDetailById(id);
        if (vo == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return vo;
    }

    private void evictPageCache() {
        Set<String> keys = new HashSet<>();
        try (Cursor<String> cursor = redisTemplate.scan(
                ScanOptions.scanOptions().match(PAGE_KEY_PREFIX + "*").count(200).build())) {
            cursor.forEachRemaining(keys::add);
            if (!keys.isEmpty()) {
                redisTemplate.unlink(keys);
            }
        } catch (Exception e) {
            log.warn("清理列表缓存失败，交给 TTL 兜底: {}", e.getMessage());
        }
    }
}
