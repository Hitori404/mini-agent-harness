"""为浏览器联调生成仅含三行合成数据的工作簿，通过标准输出传给测试进程。"""
import base64
import io
import openpyxl

sample = openpyxl.Workbook()
for row in [["月份", "销售额"], ["一月", 10], ["一月", 5], ["二月", 17]]:
    sample.active.append(row)
data = io.BytesIO()
sample.save(data)
print(base64.b64encode(data.getvalue()).decode("ascii"))
