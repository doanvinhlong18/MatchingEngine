"""Generate a concise Vietnamese section from accepted measured results only."""
import argparse
from html import escape
import json
from pathlib import Path


def number(x,digits=1):
    if x is None:return '—'
    return f'{x:,.{digits}f}'.replace(',','_').replace('.',',').replace('_','.')

def build(run):
    summary=json.loads((run/'summary.json').read_text())
    acceptance=json.loads((run/'acceptance.json').read_text())
    if not summary['main_comparison_valid'] or not acceptance['passed']:raise ValueError('Refuse report from invalid comparison')
    starts=json.loads((run/'startup-verified.json').read_text())
    protocol=json.loads((run/'protocol.json').read_text(encoding='utf-8-sig'))
    java=protocol['java_joint'];python=protocol['python']
    cells=summary['cells'];blocks=[]
    def p(text):blocks.append(('p',text))
    def heading(level,text):blocks.append((f'h{level}',text))
    def table(caption,headers,rows):blocks.append(('caption',caption));blocks.append(('table',(headers,rows)))
    name={'baseline':'Baseline','mmbert':'Baseline + mmBERT'}
    heading(2,'5.5 Đánh giá hiệu năng hệ thống')
    heading(3,'5.5.1 Môi trường và phương pháp đo')
    p('Hiệu năng được đo từ lúc client gửi yêu cầu gRPC đến khi nhận đủ phản hồi từ Engine, gồm truy hồi và gọi mmBERT. Phép đo thực hiện trên loopback, không bao gồm giao diện, backend nghiệp vụ và đồng bộ hóa đơn thuế.')
    table('Bảng 5.3. Môi trường và cấu hình đo hiệu năng', ['Thành phần','Thiết lập'], [
        ['Máy đo','Intel Core i5-10400, 6 nhân/12 luồng; RAM 32 GiB; Windows, Docker Desktop'],
        ['Engine và truy hồi','Java 11, heap 2 GiB; E5 local ONNX, 6 threads; Elasticsearch 8.19.20, 2 CPU, RAM 2 GiB'],
        ['mmBERT',f"mmbert-joint-full-epoch3, FP32; 6 CPU, RAM 4 GiB; {python['threads']} threads, batch inference {python['inference_batch']}; một worker, queue 8"],
        ['Giao tiếp',f"HTTP chunk {java['chunk']} query, tối đa {java['concurrency']} lượt gọi đồng thời; chờ cấp quyền 100 ms; ngân sách mô hình 10 giây, deadline gRPC 30 giây"],
        ['Dữ liệu','Danh mục tái dựng 7.679 ứng viên; 500 query Test500 và 240 query Hard240'],
    ])
    p('Hai luồng dùng chung BM25, E5, RRF và kiểm tra thuộc tính. Baseline lấy Top-1; baseline + mmBERT gửi đúng Top-5 cho mọi query đủ năm ứng viên, kể cả exact; thiếu ứng viên thì giữ baseline. Query chỉ có tên, ứng viên giữ tên và đơn vị; không dùng GTE hoặc ngưỡng chấp nhận bổ sung.')
    p('Danh mục và vector được nạp trước khi đo. Mỗi luồng warm-up tối thiểu 30 request và 30 giây; mẫu warm-up không tham gia thống kê. Phép đo độ trễ chạy ba lượt qua đủ 740 query với batch 1, 5 và 20, đồng thời 1. Phép đo tải dùng batch 5, đồng thời 1, 2 và 4 trong 180 giây mỗi ô, lặp workload và không retry; thông lượng tính theo thời gian thực, gồm thời gian chờ các request đang chạy kết thúc.')
    if (run.parent/'completion.json').exists() and (run.parent/'ranking.json').exists():
        p('Cấu hình được chọn trên dev theo thông lượng hoàn tất qua sàng lọc 14 phương án và đo lặp ba lần hai phương án tốt nhất. Checkpoint giữ nguyên; quyết định trên cùng shortlist của 740 query không thay đổi.')
    heading(3,'5.5.2 Độ trễ xử lý của hai luồng')
    warm=sorted((s for s in cells if s['phase']=='warm'),key=lambda s:(s['batch_size'],s['config']))
    table('Bảng 5.4. Độ trễ gRPC sau warm-up theo kích thước batch', ['Query/request','Cấu hình','Số request','P50 (ms)','P95 (ms)'], [
        [str(s['batch_size']),name[s['config']],number(s['requests'],0),number(s['full_path_latency']['p50_ms']),number(s['full_path_latency']['p95_ms'])] for s in warm])
    p('P50 và P95 tính theo thời gian hoàn tất toàn request. Các ô đo không có lỗi hoặc fallback; NONE được tính là inference hoàn tất.')
    b=next(s for s in warm if s['config']=='baseline' and s['batch_size']==5)
    m=next(s for s in warm if s['config']=='mmbert' and s['batch_size']==5)
    p(f"Ở batch 5, bổ sung mmBERT làm P50 tăng từ {number(b['full_path_latency']['p50_ms'])} ms lên {number(m['full_path_latency']['p50_ms'])} ms.")
    py=[s['python_ready_ms']/1000 for s in starts];ja=[s['java_process']['spawn_to_ready_ms']/1000 for s in starts]
    p(f"Ba lần khởi động lại tiến trình ghi nhận thời gian đến readiness của Python {number(min(py),2)}–{number(max(py),2)} giây và Java {number(min(ja),2)}–{number(max(ja),2)} giây, gồm nạp mô hình và warm-up; không xóa cache hệ điều hành.")
    heading(3,'5.5.3 Khả năng phục vụ, giới hạn và hướng hoàn thiện')
    load=sorted((s for s in cells if s['phase']=='load'),key=lambda s:(s['concurrency'],s['config']))
    table('Bảng 5.5. Kết quả phát tải với batch 5 trong 180 giây mỗi ô', ['Đồng thời','Cấu hình','Request hoàn tất đủ luồng/tổng request','Query/s','P95 (ms)','Fallback (%)'], [
        [str(s['concurrency']),name[s['config']],number(s['full_path_latency']['n'],0)+'/'+number(s['requests'],0),number(s['full_path_queries_per_second'],2),number(s['full_path_latency']['p95_ms']),number(100*s['fallback_requests']/s['requests'],2)] for s in load])
    error=sum(s['error_requests'] for s in load);timeout=sum(s['timeout_requests'] for s in load)
    p(f"Mỗi request trong Bảng 5.5 gồm năm query. Số hoàn tất, Query/s và P95 chỉ tính request chạy đủ luồng. Ghi nhận {number(error,0)} lỗi gRPC, {number(timeout,0)} timeout và {number(sum(s['fallback_requests'] for s in load),0)} request fallback.")
    old_path=run.parent/'before-summary.json'
    if old_path.exists() and java['concurrency']==4:
        old=json.loads(old_path.read_text(encoding='utf-8-sig'))
        before=next(s for s in old['cells'] if s['phase']=='load' and s['config']=='mmbert' and s['concurrency']==4)
        after=next(s for s in load if s['config']=='mmbert' and s['concurrency']==4)
        p(f"Ở mức đồng thời 4, so với lượt trước tối ưu, fallback giảm từ {number(before['fallback_rate']*100,2)}% xuống {number(after['fallback_rate']*100,2)}%; thông lượng hoàn tất thay đổi từ {number(before['full_path_queries_per_second'],2)} lên {number(after['full_path_queries_per_second'],2)} query/s. Các lượt đo dùng cùng máy và workload, được thực hiện ở các thời điểm khác nhau.")
        components=after['components']
        p(f"Python thực thi inference bằng một worker nên các request đồng thời phải chờ. Ở mức đồng thời 4, P50 chờ tại Python là {number(components['python_queue_ms']['p50_ms'])} ms và inference là {number(components['python_inference_ms']['p50_ms'])} ms, tính theo HTTP chunk.")
    python_key=next((key for s in cells for key in s['resources'] if key not in ('java','latency-ch5-es')),None)
    resource_text=[]
    for key,label in [('java','Java'),(python_key,'Python')]:
        vals=[s['resources'][key] for s in cells if key in s['resources'] and (key=='java' or s['config']=='mmbert')]
        if vals:resource_text.append(f"{label} dùng tối đa {number(max(v['max_rss_mib'] for v in vals)/1024,2)} GiB RAM, CPU trung bình theo ô {number(min(v['mean_cpu_percent'] for v in vals))}–{number(max(v['mean_cpu_percent'] for v in vals))}%")
    if resource_text:p('; '.join(resource_text)+'. CPU 100% tương ứng một CPU logic.')
    p('Bổ sung mmBERT làm tăng độ trễ; tăng mức đồng thời từ 2 lên 4 không làm tăng thêm thông lượng đáng kể trên cấu hình này. Kết quả chỉ áp dụng cho gRPC local trên catalog tái dựng, chưa đại diện cho production hoặc chất lượng matching. Cần đo trong môi trường triển khai trước khi xác định mức tải phục vụ.')
    html=[];md=[]
    for kind,value in blocks:
        if kind=='table':
            headers,rows=value
            widths={2:[22,78],5:[15,32,17,18,18],6:[9,27,25,13,14,12]}[len(headers)]
            cell_style='font-family:Times New Roman;font-size:12pt;line-height:115%;text-indent:0pt;margin:0;'
            html.append('<table style="border-collapse:collapse;width:100%;font-family:Times New Roman;font-size:12pt"><colgroup>'+''.join(f'<col style="width:{w}%">' for w in widths)+'</colgroup><thead><tr>'+''.join('<th style="border:1px solid #999;padding:3pt;background:#eee"><p style="'+cell_style+'text-align:center"><b>'+escape(h)+'</b></p></th>' for h in headers)+'</tr></thead><tbody>'+''.join('<tr>'+''.join('<td style="border:1px solid #999;padding:3pt;vertical-align:top"><p style="'+cell_style+'text-align:'+('left' if len(headers)==2 or j==1 else 'center')+'">'+escape(str(c))+'</p></td>' for j,c in enumerate(row))+'</tr>' for row in rows)+'</tbody></table>')
            md.append('| '+' | '.join(headers)+' |\n| '+' | '.join(['---']*len(headers))+' |\n'+'\n'.join('| '+' | '.join(row)+' |' for row in rows))
        else:
            tag='p' if kind=='caption' else kind
            style='font-family:Times New Roman;color:#000;'
            style+=('font-size:14pt;font-weight:bold;margin:12pt 0 6pt;' if kind=='h2' else 'font-size:13pt;font-weight:bold;margin:10pt 0 6pt;' if kind=='h3' else 'font-size:12pt;font-weight:bold;text-align:center;margin:8pt 0 4pt;' if kind=='caption' else 'font-size:13pt;line-height:150%;text-align:justify;text-indent:28.35pt;margin:0 0 6pt;')
            html.append(f'<{tag} style="{style}">{escape(value)}</{tag}>')
            md.append(('#'*int(kind[1])+' ' if kind.startswith('h') else '')+value)
    (run/'chapter5-latency.html').write_text(''.join(html),encoding='utf-8')
    (run/'chapter5-latency.md').write_text('\n\n'.join(md)+'\n',encoding='utf-8')
    (run/'chapter5-blocks.json').write_text(json.dumps(blocks,ensure_ascii=False,indent=2),encoding='utf-8')

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--run',type=Path,required=True);args=parser.parse_args();build(args.run)
