package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.workbench.dto.NotebookDTO.Plan;
import com.xq.miniagent.workbench.dto.NotebookDTO.Preference;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.NotebookMapper;
import com.xq.miniagent.workbench.mapper.NotebookMapper.Entry;
import com.xq.miniagent.workbench.service.NotebookService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

/** 不自动从普通聊天提取偏好。所有写入使用单条条件语句。 */
@Service
@RequiredArgsConstructor
public class NotebookServiceImpl implements NotebookService {
    private final NotebookMapper notebook;
    private final TaskMapper tasks;
    private final CheckpointCodec codec;
    private final ObjectMapper json;

    /** {@inheritDoc} */
    @Override
    public List<Entry> list(String caller) {
        return notebook.list(caller);
    }

    /** {@inheritDoc} */
    @Override
    public String save(String caller, String id, Preference preference) {
        codec.checkContent(json.writeValueAsString(preference));
        if (id == null) {
            String created = UUID.randomUUID().toString();
            notebook.add(caller, created, preference);
            return created;
        }
        require(notebook.edit(caller, id, preference) == 1);
        return id;
    }

    /** {@inheritDoc} */
    @Override
    public void remove(String caller, String id) {
        require(notebook.remove(caller, id) == 1);
    }

    /** {@inheritDoc} */
    @Override
    public Plan plan(String caller, String task) {
        require(tasks.getOwned(task, caller) != null);
        String stored = notebook.plan(task);
        return stored == null ? new Plan(List.of()) : json.readValue(stored, Plan.class);
    }

    /** {@inheritDoc} */
    @Override
    public void update(String caller, String task, Plan plan) {
        require(tasks.getOwned(task, caller) != null);
        String items = json.writeValueAsString(plan);
        codec.checkContent(items);
        notebook.savePlan(task, items);
    }

    private void require(boolean found) {
        if (!found) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
    }
}
