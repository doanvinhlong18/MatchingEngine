const fs = require('fs');
const path = require('path');
const pptxgen = require('pptxgenjs');
const JSZip = require('jszip');

const ROOT = path.resolve(__dirname, '..');
const PREVIEW = path.join(ROOT, 'target', 'academic-progress');
const PPTX_FILE = path.join(__dirname, 'Material-Goods-Matching-Academic-Progress.pptx');
const SCRIPT_FILE = path.join(__dirname, 'Kich-ban-thuyet-trinh-Material-Goods-Matching.docx');
const REVIEW_DATE = '14/10/2026';

const references = [
  { id: 1, short: 'Broder, 1997', title: 'On the resemblance and containment of documents', authors: 'A. Z. Broder', venue: 'Compression and Complexity of Sequences 1997, pp. 21–29', doi: '10.1109/SEQUEN.1997.666900', url: 'https://doi.org/10.1109/SEQUEN.1997.666900', role: 'Cơ sở độ tương tự tập token/shingle. Dự án dùng Jaccard trực tiếp, không triển khai MinHash của paper.' },
  { id: 2, short: 'Levenshtein, 1965/1966', title: 'Binary codes capable of correcting deletions, insertions, and reversals', authors: 'V. I. Levenshtein', venue: 'Bản gốc: Doklady Akademii Nauk SSSR 163(4), 845–848 (1965); bản dịch Anh: Soviet Physics Doklady 10(8), 707–710 (1966)', url: 'https://www.mathnet.ru/eng/dan31411', role: 'Cơ sở edit distance. Code dùng thêm, xóa, thay ký tự với chi phí đơn vị; không triển khai phép đảo chuỗi trong tên paper.' },
  { id: 3, short: 'Robertson & Zaragoza, 2009', title: 'The Probabilistic Relevance Framework: BM25 and Beyond', authors: 'S. Robertson và H. Zaragoza', venue: 'Foundations and Trends in Information Retrieval 3(4), 333–389 (bản PDF xuất bản gốc)', doi: '10.1561/1500000019', url: 'https://doi.org/10.1561/1500000019', role: 'Cơ sở truy hồi xác suất và BM25; không phải kết quả benchmark của đồ án.' },
  { id: 4, short: 'Reimers & Gurevych, 2019', title: 'Sentence-BERT: Sentence Embeddings using Siamese BERT-Networks', authors: 'N. Reimers và I. Gurevych', venue: 'EMNLP-IJCNLP 2019, pp. 3982–3992', doi: '10.18653/v1/D19-1410', url: 'https://aclanthology.org/D19-1410/', role: 'Cơ sở biểu diễn câu thành vector. SBERT là nghiên cứu nền, không phải model embedding đang cấu hình trong dự án.' },
  { id: 5, short: 'Cormack et al., 2009', title: 'Reciprocal Rank Fusion outperforms Condorcet and individual Rank Learning Methods', authors: 'G. V. Cormack, C. L. A. Clarke và S. Büttcher', venue: 'SIGIR 2009, pp. 758–759', doi: '10.1145/1571941.1572114', url: 'https://plg.uwaterloo.ca/~gvcormac/cormacksigir09-rrf.pdf', role: 'Hợp nhất bằng tổng 1/(k + rank), không cộng trực tiếp điểm BM25 và vector. Dự án cấu hình k = 60.' },
  { id: 6, short: 'Nogueira & Cho, 2019', title: 'Passage Re-ranking with BERT', authors: 'R. Nogueira và K. Cho', venue: 'arXiv preprint 1901.04085 (2019)', doi: '10.48550/arXiv.1901.04085', url: 'https://arxiv.org/abs/1901.04085', role: 'Cơ sở reranking đọc chung query và candidate; không phải model huấn luyện riêng cho dữ liệu vật tư của đồ án.' },
  { id: 7, short: 'Thakur et al., 2021', title: 'BEIR: A Heterogenous Benchmark for Zero-shot Evaluation of Information Retrieval Models', authors: 'N. Thakur, N. Reimers, A. Rücklé, A. Srivastava và I. Gurevych', venue: 'NeurIPS 2021, Datasets and Benchmarks Track', doi: '10.48550/arXiv.2104.08663', url: 'https://arxiv.org/abs/2104.08663', role: 'So sánh các họ retriever trên nhiều miền; không suy ra chất lượng miền vật tư tiếng Việt chỉ từ benchmark tổng quát.' },
  { id: 8, short: 'Wang et al., 2024', title: 'Multilingual E5 Text Embeddings: A Technical Report', authors: 'L. Wang, N. Yang, X. Huang, L. Yang, R. Majumder và F. Wei', venue: 'arXiv technical report 2402.05672 (2024)', doi: '10.48550/arXiv.2402.05672', url: 'https://arxiv.org/abs/2402.05672', role: 'Liên hệ model intfloat/multilingual-e5-small, 384 chiều. Không tuyên bố đã fine-tune E5 bằng dữ liệu đồ án.' },
  { id: 9, short: 'Zhang et al., 2024', title: 'mGTE: Generalized Long-Context Text Representation and Reranking Models for Multilingual Text Retrieval', authors: 'X. Zhang và cộng sự', venue: 'EMNLP 2024 Industry Track, pp. 1393–1412', doi: '10.18653/v1/2024.emnlp-industry.103', url: 'https://aclanthology.org/2024.emnlp-industry.103/', role: 'Liên hệ model Alibaba-NLP/gte-multilingual-reranker-base; không tuyên bố triển khai toàn bộ pipeline huấn luyện của paper.' }
];

const evidence = [
  { claim: 'Bối cảnh, Top-1 điền sẵn và Top-5 để người dùng chọn; không tự xác nhận mapping.', files: ['docs/material-goods-semantic-search-technical-report.md, mục 1–2', 'src/main/java/vn/softdreams/materialmatchingservice/grpc/MaterialMatchingGrpcServiceImpl.java'], caution: 'Confidence là điểm xếp hạng, không phải xác suất đúng đã hiệu chỉnh.' },
  { claim: 'Baseline Exact/Jaccard/Levenshtein và hybrid BM25/vector/RRF/attribute/reranker đã có trong code.', files: ['src/main/java/vn/softdreams/materialmatchingservice/retrieval/CandidateUnionService.java', 'src/main/java/vn/softdreams/materialmatchingservice/search/HybridMaterialSearchService.java', 'src/main/java/vn/softdreams/materialmatchingservice/search/ElasticsearchMaterialStore.java'], caution: 'Legacy dùng max score; hybrid dùng RRF và lexical tie-break, không cộng tất cả điểm thành một công thức chung.' },
  { claim: 'Benchmark v1: 5.619 dòng nguồn; 875 query gold và 875 catalog item giả; train/dev/test = 556/166/153.', files: ['benchmark/datasets/v1/manifest.json', 'benchmark/datasets/v1/README.md'], caution: 'Ground truth synthetic, deterministic, closed-set; chưa phải nhãn production do con người kiểm duyệt. 5.619 là dòng nguồn, không phải số hàng hóa duy nhất.' },
  { claim: 'Đã có đánh giá local Phase 3 và các cấu hình ablation.', files: ['benchmark/reports/v1/accuracy-elasticsearch-hybrid-tei-phase3-summary.json', 'docs/elasticsearch-hybrid-verification.md, Phase 3'], caution: 'Report ghi Accuracy@1 = 96,08% trên 153 query test tổng hợp; không suy rộng sang production. Không cần đọc số này trong phần trình bày 6 slide.' },
  { claim: 'Dev hiện dùng multilingual-e5-small và gte-multilingual-reranker-base; flags attribute/reranker mặc định bật ở dev.', files: ['src/main/resources/config/application-dev.yml, material-matching.search'], caution: 'Một số tài liệu cũ nói flags mặc định tắt; mô tả cấu hình hiện tại ưu tiên code. Không đồng nghĩa rollout production.' },
  { claim: 'Có code online evaluation; chưa có bằng chứng hiệu quả nghiệp vụ trên production trong phạm vi báo cáo.', files: ['docs/online-semantic-search-evaluation.md', 'src/main/java/vn/softdreams/materialmatchingservice/search/evaluation/OnlineEvaluationService.java', 'docs/elasticsearch-hybrid-verification.md, Chưa verify'], caution: 'Experiment, nhãn người dùng, staged full reindex và Learning-to-Rank phải được kiểm chứng riêng; không gọi là kết quả đã đạt.' }
];

const scripts = [
  {
    section: '1. Giới thiệu đề tài và đặt vấn đề',
    title: 'Từ mô tả trên chứng từ đến mã hàng đúng',
    duration: '1 phút 20 giây – 1 phút 40 giây',
    message: 'Gợi ý hàng hóa đúng trong danh mục doanh nghiệp, không chỉ tìm chuỗi giống nhau.',
    cue: 'Chỉ lần lượt vào mô tả đầu vào, bộ matching và danh mục; nhấn cụm “người dùng xác nhận”.',
    paragraphs: [
      'Kính thưa thầy cô, em xin trình bày tiến độ đồ án Material Goods Matching Engine. Đề tài xuất phát từ nhu cầu đối chiếu mô tả vật tư trên hóa đơn hoặc chứng từ với danh mục hàng hóa đang quản lý trong phần mềm kế toán.',
      'Khó khăn là bên xuất hóa đơn và doanh nghiệp sử dụng phần mềm không nhất thiết đặt tên hàng giống nhau. Cùng một mặt hàng có thể được ghi thiếu dấu, viết tắt, đổi thứ tự từ hoặc dùng tên gọi khác. Nếu người dùng phải tìm và chọn từng dòng thì thao tác đối chiếu bị lặp lại, đồng thời vẫn có nguy cơ chọn nhầm mặt hàng gần tên.',
      'Ở ví dụ minh họa trên slide, đầu vào là một mô tả bút bi Thiên Long màu xanh, đầu không phẩy năm milimét. Hệ thống cần tìm vật tư phù hợp trong đúng danh mục của doanh nghiệp, thay vì chỉ tìm một tên có nhiều từ trùng nhất. Đây là ví dụ giải thích bài toán, không phải một kết quả chạy thử mới.',
      'Đầu ra hiện tại là kết quả ưu tiên để điền sẵn và danh sách tối đa năm gợi ý cho người dùng kiểm tra, chọn lại. Vì vậy, tự động hóa ở đây là tự động truy hồi và xếp hạng; không có nghĩa hệ thống tự xác nhận mọi ánh xạ. Lý do em chọn đề tài là bài toán vừa có giá trị ứng dụng, vừa kết hợp xử lý ngôn ngữ, tìm kiếm thông tin và các ràng buộc nghiệp vụ.',
      'Từ bối cảnh này, em xin làm rõ những khó khăn mà một phương pháp so khớp đơn lẻ chưa xử lý đầy đủ.'
    ],
    refs: [], internal: [0],
    caution: 'Không đưa ra tỷ lệ giảm thao tác hoặc thời gian tiết kiệm vì chưa có nghiên cứu người dùng chứng minh.'
  },
  {
    section: '1. Giới thiệu đề tài và đặt vấn đề',
    title: 'Giống tên chưa chắc là cùng một vật tư',
    duration: '1 phút 20 giây – 1 phút 40 giây',
    message: 'Đồng thời xử lý biến thể ngôn ngữ, khác biệt quy cách và phạm vi doanh nghiệp.',
    cue: 'Đi qua ba khối; dừng ở cặp 0,5 mm / 0,7 mm để làm rõ sai khác nghiệp vụ.',
    paragraphs: [
      'Bài toán có ba nhóm khó khăn chính. Nhóm đầu tiên là cách diễn đạt không đồng nhất: chẳng hạn “but bi xanh” và “bút bi màu xanh” gần nhau về nội dung nhưng không giống hệt về chuỗi. Chuẩn hóa dấu, chữ hoa và khoảng trắng giúp một phần, nhưng không giải quyết hết tên viết tắt hoặc từ đồng nghĩa.',
      'Nhóm thứ hai là thuộc tính quyết định danh tính sản phẩm. Hai tên bút bi chỉ khác đầu không phẩy năm và không phẩy bảy milimét có thể rất giống nhau về chữ, nhưng lại là hai quy cách khác nhau. Một mô hình nhận ra ngữ nghĩa chung là “bút bi” vẫn có thể xếp nhầm nếu bỏ qua con số, màu hoặc model.',
      'Nhóm thứ ba là phạm vi danh mục. Kết quả phải thuộc đúng nguồn dữ liệu và đúng doanh nghiệp. Cùng một mô tả có thể xuất hiện ở nhiều công ty; độ giống tên không cho phép hệ thống lấy vật tư của công ty khác.',
      'Baseline lexical trong dự án đã có Exact, Jaccard và Levenshtein. Exact tốt khi mã hoặc tên chuẩn hóa trùng nhau; Jaccard xử lý tập từ đảo thứ tự; Levenshtein hỗ trợ lỗi gõ. Các nhánh này được hợp nhất bằng cách giữ điểm cao nhất cho từng ứng viên, chứ không chạy nối tiếp theo kiểu nhánh trước thất bại mới thử nhánh sau.',
      'Hạn chế chung là chúng chủ yếu nhìn vào bề mặt chuỗi, nên chưa đủ cho mô tả ít trùng từ nhưng gần nghĩa. Đây là lý do em khảo sát thêm truy hồi ngữ nghĩa, đồng thời giữ kiểm tra quy cách thay vì chỉ thay toàn bộ baseline bằng một mô hình neural.'
    ],
    refs: [1, 2], internal: [0, 1],
    caution: 'Các cặp mô tả là ví dụ minh họa tự dựng, không phải lỗi đã đo trên production.'
  },
  {
    section: '2. Tổng quan tài liệu và nghiên cứu liên quan',
    title: 'Từ so khớp chuỗi đến truy hồi ngữ nghĩa',
    duration: '1 phút 35 giây – 1 phút 55 giây',
    message: 'Các họ phương pháp bổ sung cho nhau; không có phương pháp duy nhất phù hợp mọi truy vấn.',
    cue: 'Không đọc toàn bộ bảng; đối chiếu ba hàng lexical với BM25 và embedding.',
    paragraphs: [
      'Bảng này so sánh định tính năm phương pháp nền tảng, không phải bảng xếp hạng kết quả thử nghiệm. Exact có ưu điểm rõ ràng và dễ giải thích khi mã hoặc tên đã chuẩn hóa trùng nhau, nhưng không xử lý được cách gọi khác. Jaccard so giao và hợp của tập token nên ít phụ thuộc thứ tự từ; đổi lại, nó không hiểu hai từ khác nhau có thể cùng nghĩa.',
      'Về cơ sở tài liệu, nghiên cứu của Broder năm 1997 bàn về độ tương tự văn bản qua tập token hoặc shingle. Đồ án chỉ sử dụng Jaccard trực tiếp, không sử dụng toàn bộ kỹ thuật lấy mẫu của paper. Levenshtein là cơ sở cho khoảng cách chỉnh sửa; trong code, em dùng các phép thêm, xóa và thay ký tự rồi chuẩn hóa thành điểm tương tự.',
      'Với truy hồi trên chỉ mục, BM25 là baseline từ khóa dựa trên tần suất từ, độ hiếm và độ dài văn bản, được hệ thống hóa trong tài liệu của Robertson và Zaragoza. Nó phù hợp khi mã hoặc từ khóa quan trọng còn xuất hiện, nhưng hạn chế khi query và danh mục dùng từ khác nhau.',
      'Embedding chuyển văn bản thành vector để tìm các mô tả gần nghĩa. Sentence-BERT là một nghiên cứu nền cho hướng biểu diễn câu này; còn model đang cấu hình trong dự án là multilingual E5 small, không phải em trực tiếp dùng hay huấn luyện lại SBERT.',
      'Đổi lại, gần nghĩa không tự bảo đảm đúng model hay quy cách, và embedding cần tài nguyên suy luận. Từ so sánh này, em lựa chọn hướng kết hợp lexical với semantic, thay vì khẳng định phương pháp neural luôn tốt hơn. Phần tiếp theo giải thích cách hợp nhất và xếp hạng lại các ứng viên.'
    ],
    refs: [1, 2, 3, 4, 8], internal: [1, 4],
    caution: 'Nguồn [2] có bản gốc 1965 và bản dịch Anh 1966. SBERT [4] là cơ sở học thuật; cấu hình thực tế dùng E5 [8].'
  },
  {
    section: '2. Tổng quan tài liệu và nghiên cứu liên quan',
    title: 'Hybrid Search: truy hồi rộng, kiểm tra kỹ',
    duration: '1 phút 35 giây – 1 phút 55 giây',
    message: 'Thích nghi và đánh giá pipeline cho miền vật tư, không tuyên bố phát minh RRF hay cross-encoder.',
    cue: 'Theo hai nhánh BM25/vector vào RRF; nhấn kiểm tra thuộc tính trước reranker và bảo vệ exact.',
    paragraphs: [
      'Hybrid Search kết hợp hai tín hiệu bổ sung: từ khóa giữ mã và tên có bằng chứng trực tiếp, còn vector hỗ trợ các cách diễn đạt gần nghĩa. BEIR đánh giá nhiều họ truy hồi trên các miền khác nhau, qua đó nhắc rằng hiệu quả ở benchmark tổng quát không tự bảo đảm hiệu quả trên dữ liệu vật tư tiếng Việt.',
      'Hai nhánh trả điểm khác thang đo, nên đồ án dùng Reciprocal Rank Fusion của Cormack và cộng sự. RRF cộng đóng góp dựa trên thứ hạng của ứng viên, thay vì cộng trực tiếp điểm BM25 với điểm vector. Ưu điểm là đơn giản và không cần huấn luyện bộ hợp nhất; hạn chế là bản thân nó không kiểm tra được một quy cách có xung đột hay không.',
      'Vì vậy, sau hợp nhất, pipeline kiểm tra model, màu và các thuộc tính đo lường. Tiếp đó, nếu các ứng viên đứng đầu còn khó phân biệt, cross-encoder đọc chung query và từng ứng viên để xếp hạng lại. Nghiên cứu Passage Re-ranking with BERT là cơ sở cho cách tiếp cận này; model hiện cấu hình thuộc họ mGTE đa ngôn ngữ. Reranking tốn chi phí hơn nên chỉ áp dụng cho shortlist và trường hợp cần thiết.',
      'Các kết quả exact được bảo vệ, và người dùng vẫn là người xác nhận cuối cùng. Những thành phần này đã có trong code và được đánh giá local; em không trình bày chúng như tính năng hoàn toàn chưa thực hiện.',
      'Khoảng trống em xác định là khoảng trống ứng dụng và bằng chứng của chính dự án: pipeline cần được kiểm chứng trên tiếng Việt, các quy cách dễ nhầm và danh mục đúng doanh nghiệp. Đồ án chưa có đủ nhãn open-set do người dùng kiểm duyệt để kết luận về hiệu quả thực tế. Đây không phải tuyên bố rằng chưa từng có nghiên cứu hybrid matching trước đó.'
    ],
    refs: [5, 6, 7, 9], internal: [1, 3, 4],
    caution: 'Exact được ưu tiên trong tập ứng viên đã truy hồi và bỏ qua attribute/reranker; không khẳng định tìm mọi exact ngoài tập ứng viên. RRF không tự giải quyết business constraints.'
  },
  {
    section: '3. Mục tiêu và phạm vi nghiên cứu',
    title: 'Mục tiêu: gợi ý đúng, an toàn, đo được',
    duration: '1 phút 20 giây – 1 phút 40 giây',
    message: 'Đánh giá ranking cùng với ràng buộc nghiệp vụ và chi phí vận hành.',
    cue: 'Đọc ba trụ cột như ba câu hỏi nghiên cứu, không phải ba kết quả đã đạt.',
    paragraphs: [
      'Mục tiêu tổng quát của đồ án là xây dựng và đánh giá hệ thống gợi ý tối đa năm vật tư phù hợp từ mô tả chứng từ, bảo đảm đúng danh mục doanh nghiệp và hỗ trợ người dùng đưa ra lựa chọn cuối cùng.',
      'Mục tiêu cụ thể thứ nhất là chất lượng truy hồi và xếp hạng. Em cần so sánh baseline lexical với hybrid, đồng thời dùng ablation để xem kiểm tra thuộc tính và reranker đóng góp như thế nào. Các thước đo gồm Accuracy ở vị trí đầu tiên, Recall trong năm kết quả, MRR và NDCG. Đây là cách đánh giá nhiều khía cạnh, thay vì chỉ báo một tỷ lệ đúng tổng hợp.',
      'Mục tiêu thứ hai là an toàn nghiệp vụ và tính ổn định: không làm tụt kết quả exact, không lẫn doanh nghiệp, và kiểm tra các xung đột thuộc tính. Khi thành phần semantic không khả dụng, hệ thống cần giữ được đường fallback. Đồng thời phải đo độ trễ, vì một cải thiện xếp hạng quá chậm có thể không phù hợp luồng nhập chứng từ.',
      'Mục tiêu thứ ba là khả năng kiểm chứng ngoài benchmark tổng hợp. Cần thu thập nhãn có người kiểm duyệt và đánh giá mức độ người dùng chấp nhận gợi ý. Đây là phần nghiên cứu tiếp theo, chưa phải hiệu quả nghiệp vụ đã được chứng minh.',
      'Phạm vi trực tiếp là mô tả văn bản tiếng Việt và danh mục theo nguồn dữ liệu, doanh nghiệp. Đồ án không đặt mục tiêu nhận dạng hình ảnh hóa đơn, tự quyết định mọi ánh xạ hay huấn luyện một mô hình ngôn ngữ nền từ đầu. Hướng nghiên cứu tập trung vào lựa chọn, kết hợp và đánh giá các thành phần phù hợp bài toán.'
    ],
    refs: [], internal: [0, 1, 3, 5],
    caution: 'Các mục tiêu là tiêu chí đánh giá, không phải lời khẳng định toàn bộ tiêu chí đã đạt trên production.'
  },
  {
    section: '3. Mục tiêu và phạm vi nghiên cứu',
    title: 'Bằng chứng hiện tại và bước nghiên cứu tiếp theo',
    duration: '1 phút 25 giây – 1 phút 45 giây',
    message: 'Đã có hệ thống và benchmark local; tiếp theo là nhãn thật, open-set và đánh giá người dùng.',
    cue: 'Tách rõ ba cột: dữ liệu hiện có, phần đã thực hiện và phần cần kiểm chứng tiếp.',
    paragraphs: [
      'Để kết thúc, em phân biệt rõ bằng chứng hiện tại với định hướng tiếp theo. Bộ benchmark version một được xây dựng từ năm nghìn sáu trăm mười chín dòng dữ liệu nguồn. Sau xử lý, có tám trăm bảy mươi lăm query gold và catalog giả tương ứng, chia train, dev, test lần lượt là năm trăm năm mươi sáu, một trăm sáu mươi sáu và một trăm năm mươi ba.',
      'Điểm quan trọng là nhãn đúng được tạo bằng biến đổi xác định và giữ nghĩa, không phải nhãn production đã được con người kiểm duyệt. Bài toán đánh giá hiện tại là closed-set, tức mỗi query có đích đúng trong catalog giả. Vì vậy, kết quả local chỉ là bằng chứng trong điều kiện này, không được suy rộng thành độ chính xác khi gặp vật tư mới hoặc catalog thật thiếu dữ liệu.',
      'Về phần đã thực hiện, dự án có baseline lexical, hybrid BM25 và vector, RRF, kiểm tra thuộc tính và reranker. Đã có report đánh giá local và ablation. Các thành phần đồng bộ catalog cũng có trong code, nhưng báo cáo này không coi việc rollout dữ liệu thật hoặc full reindex staged là đã hoàn tất chỉ dựa vào sự tồn tại của code.',
      'Bước tiếp theo là xây dựng tập nhãn người kiểm duyệt trên catalog thật, bổ sung tình huống không có hàng phù hợp và phân tích các lỗi quy cách. Sau đó mới triển khai đánh giá người dùng có kiểm soát, so sánh chất lượng với độ trễ và mức chấp nhận gợi ý. Học từ feedback hoặc Learning-to-Rank là hướng dài hạn khi có đủ dữ liệu.',
      'Tóm lại, đồ án đã có nền tảng kỹ thuật để nghiên cứu. Phần cần củng cố tiếp là bằng chứng khái quát hóa và hiệu quả trong nghiệp vụ thực tế. Em xin hết phần báo cáo và mong nhận được góp ý của thầy cô.'
    ],
    refs: [], internal: [2, 3, 5],
    caution: '875 không phải số nhãn con người đã duyệt; 5.619 không phải số query test. Có code online evaluation không đồng nghĩa đã có kết quả A/B hay rollout production.'
  }
];

const pptx = new pptxgen();
pptx.defineLayout({ name: 'ACADEMIC', width: 13.333333, height: 7.5 });
pptx.layout = 'ACADEMIC';
pptx.author = 'Material Goods Matching Engine';
pptx.subject = 'Báo cáo tiến độ đồ án ngành Khoa học máy tính';
pptx.title = 'Material Goods Matching Engine — Đặt vấn đề, nghiên cứu liên quan và mục tiêu';
pptx.lang = 'vi-VN';
pptx.theme = { headFontFace: 'Arial', bodyFontFace: 'Arial', lang: 'vi-VN' };

const colors = {
  paper: 'FAFAF7', white: 'FFFFFF', ink: '152E40', muted: '586B75',
  teal: '007E80', pale: 'EAF4F2', line: 'D4DEDE', blue: '294E78',
  lightBlue: 'EDF1F7', amber: '976016', lightAmber: 'FFF4DF', light: 'F0F2EE'
};
const layoutRecords = [];
let activePage = 0;

function text(slide, content, x, y, width, height, options = {}) {
  layoutRecords.push({ page: activePage, type: 'text', content, x, y, width, height });
  slide.addText(content, {
    x, y, w: width, h: height, fontFace: 'Arial', fontSize: 17,
    color: colors.ink, margin: 0, valign: 'mid', breakLine: false,
    fit: 'shrink', ...options
  });
}

function box(slide, x, y, width, height, fill, stroke = fill, radius = false) {
  layoutRecords.push({ page: activePage, type: 'shape', x, y, width, height });
  slide.addShape(radius ? pptx.ShapeType.roundRect : pptx.ShapeType.rect, {
    x, y, w: width, h: height, rectRadius: 0.1,
    fill: { color: fill }, line: { color: stroke, transparency: stroke === fill ? 100 : 0, width: 0.8 }
  });
}

function line(slide, x, y, width, height = 0, color = colors.line, arrow = false) {
  if (width < 0 || height < 0) { throw new Error('Connector geometry must be nonnegative'); }
  slide.addShape(pptx.ShapeType.line, {
    x, y, w: width, h: height,
    line: { color, width: 1.6, endArrowType: arrow ? 'triangle' : 'none' }
  });
}

function pill(slide, content, x, y, width, fill = colors.pale, foreground = colors.teal) {
  box(slide, x, y, width, 0.34, fill, fill, true);
  text(slide, content, x + 0.08, y + 0.035, width - 0.16, 0.25,
    { fontSize: 10, bold: true, color: foreground, align: 'center' });
}

function notesFor(index) {
  const script = scripts[index];
  const bibliography = script.refs.map(id => {
    const reference = references.find(item => item.id === id);
    return `[${id}] ${reference.short}. ${reference.title}. ${reference.url}`;
  }).join('\n');
  const sources = script.internal.map(item => evidence[item].files.join('\n')).join('\n');
  return [
    `SLIDE ${index + 1}: ${script.title}`,
    `Thời lượng dự kiến: ${script.duration}. Cần tập thử để điều chỉnh tốc độ.`,
    `Thông điệp chính: ${script.message}`,
    `Gợi ý trình bày (không đọc): ${script.cue}`,
    '\nLỜI THUYẾT TRÌNH\n', ...script.paragraphs,
    '\nLƯU Ý HỌC THUẬT (không đọc)\n', script.caution,
    '\nNGUỒN NGHIÊN CỨU\n', bibliography || 'Không dùng paper cho nhận định nghiệp vụ ở slide này.',
    '\nBẰNG CHỨNG NỘI BỘ\n', sources
  ].join('\n\n');
}

function newSlide(index, subtitle, sources) {
  activePage = index + 1;
  const slide = pptx.addSlide();
  slide.background = { color: colors.paper };
  box(slide, 0, 0, 13.333333, 0.075, colors.teal);
  const section = index < 2 ? '01 / GIỚI THIỆU & ĐẶT VẤN ĐỀ' : index < 4 ? '02 / TỔNG QUAN NGHIÊN CỨU' : '03 / MỤC TIÊU & PHẠM VI';
  text(slide, section, 0.58, 0.32, 9, 0.25, { fontSize: 10.5, bold: true, color: colors.teal, charSpacing: 1.5 });
  text(slide, scripts[index].title, 0.58, 0.86, 12.15, 0.61,
    { fontSize: index === 5 ? 28 : 30, bold: true });
  text(slide, subtitle, 0.6, 1.53, 12, 0.4, { fontSize: 13, color: colors.muted });
  text(slide, sources, 0.6, 6.77, 12.15, 0.22, { fontSize: 9.2, color: colors.muted });
  line(slide, 0.6, 7.1, 12.13);
  text(slide, `MATERIAL GOODS MATCHING ENGINE  /  ĐỒ ÁN KHMT  /  ${REVIEW_DATE}`,
    0.6, 7.19, 11.3, 0.16, { fontSize: 8, color: colors.muted });
  text(slide, `${index + 1} / 6`, 12.01, 7.17, 0.7, 0.21,
    { fontSize: 10, bold: true, color: colors.teal, align: 'right' });
  slide.addNotes(notesFor(index));
  return slide;
}

function xml(content) {
  return String(content).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;').replace(/'/g, '&apos;');
}

function paragraph(content, style = 'Normal', pageBreak = false) {
  return `<w:p><w:pPr><w:pStyle w:val="${style}"/>${pageBreak ? '<w:pageBreakBefore/>' : ''}</w:pPr><w:r><w:t xml:space="preserve">${xml(content)}</w:t></w:r></w:p>`;
}

async function writeScriptDocument() {
  const zip = new JSZip();
  const body = [];
  const add = (content, style = 'Normal', pageBreak = false) => body.push(paragraph(content, style, pageBreak));
  add('KỊCH BẢN THUYẾT TRÌNH', 'Subtitle');
  add('Material Goods Matching Engine', 'Title');
  add('Báo cáo tiến độ đồ án ngành Khoa học máy tính', 'Heading1');
  add('Giới thiệu đề tài • Tổng quan nghiên cứu • Mục tiêu và phạm vi', 'Subtitle');
  add(`Đối chiếu tài liệu và code ngày ${REVIEW_DATE}.`);
  add('6 slide • Khoảng 9–11 phút, chưa gồm hỏi đáp.', 'Heading2');
  add('Cách dùng tài liệu', 'Heading2');
  add('Mỗi slide có lời thoại hoàn chỉnh, thông điệp chính và chỉ dẫn trình bày. Chỉ đọc phần “Lời thuyết trình”; các mục nguồn và lưu ý dùng để chuẩn bị hoặc trả lời giảng viên. Thời lượng là ước lượng; cần tập nói một lượt để điều chỉnh nhịp.');
  add('Cấu trúc bài nói', 'Heading2');
  add('Slide 1–2: Bối cảnh và bài toán. Slide 3–4: Các phương pháp, paper liên quan và hướng tiếp cận. Slide 5–6: Mục tiêu, phạm vi, hiện trạng và định hướng.');
  add('Nguyên tắc diễn giải bằng chứng', 'Heading2');
  add('Ví dụ trên slide là minh họa. Benchmark hiện tại là closed-set tổng hợp; nhãn không phải production đã được con người kiểm duyệt. Có code và report local không đồng nghĩa đã hoàn tất rollout hoặc có hiệu quả nghiệp vụ đo được.');
  add('Không sử dụng docs/du-lieu-input-output-hien-trang.md theo phạm vi người dùng yêu cầu trước đó.', 'Small');
  scripts.forEach((script, index) => {
    add(`SLIDE ${index + 1} / ${script.section}`, 'Subtitle', true);
    add(script.title, 'Heading1');
    add(`Thời lượng dự kiến: ${script.duration}`, 'Small');
    add(`Thông điệp: ${script.message}`, 'Callout');
    add(`Gợi ý trình bày: ${script.cue}`, 'Small');
    add('Lời thuyết trình', 'Heading2');
    script.paragraphs.forEach(content => add(content));
    add(`Lưu ý, không đọc: ${script.caution}`, 'Small');
    add(`Nguồn paper: ${script.refs.length ? script.refs.map(id => `[${id}]`).join(', ') : 'Không áp dụng; xem bằng chứng nội bộ.'}`, 'Small');
  });
  references.forEach((reference, index) => {
    if (index === 0 || index === 5) {
      add(index === 0 ? 'TÀI LIỆU THAM KHẢO' : 'TÀI LIỆU THAM KHẢO — TIẾP', 'Heading1', true);
      add('Số [n] thống nhất với slide và speaker notes. Paper là cơ sở phương pháp, không phải bằng chứng kết quả trên dữ liệu đồ án.', 'Small');
    }
    add(`[${reference.id}] ${reference.authors}. ${reference.title}.`, 'Reference');
    add(reference.venue + (reference.doi ? `. DOI: ${reference.doi}.` : '.'), 'Small');
    body.push(`<w:p><w:pPr><w:pStyle w:val="Small"/></w:pPr><w:hyperlink r:id="ref${reference.id}"><w:r><w:rPr><w:color w:val="007E80"/><w:u w:val="single"/></w:rPr><w:t>${xml(reference.url)}</w:t></w:r></w:hyperlink></w:p>`);
    add(`Liên hệ với đồ án: ${reference.role}`, 'Small');
  });
  evidence.forEach((item, index) => {
    if (index === 0 || index === 3) {
      add(index === 0 ? 'ĐỐI CHIẾU BẰNG CHỨNG NỘI BỘ' : 'ĐỐI CHIẾU BẰNG CHỨNG — TIẾP', 'Heading1', true);
      add('Phụ lục chuẩn bị trả lời, không nằm trong lời thoại. Các số liệu đọc từ artifact có sẵn; không chạy lại benchmark trong lần tạo slide này.', 'Small');
    }
    add(`${index + 1}. ${item.claim}`, 'Heading2');
    item.files.forEach(file => add(file, 'Source'));
    add(`Giới hạn: ${item.caution}`, 'Small');
  });
  add('GỢI Ý TRẢ LỜI CÂU HỎI', 'Heading1', true);
  const answers = [
    ['Đóng góp mới là gì?', 'Không nhận RRF, embedding hay cross-encoder là thuật toán mới của đồ án. Đóng góp hướng tới thiết kế, thích nghi và đánh giá pipeline trên dữ liệu vật tư tiếng Việt, gắn với quy cách, scope doanh nghiệp và giới hạn latency.'],
    ['Vì sao không chỉ dùng embedding?', 'Gần nghĩa không đồng nghĩa cùng model hoặc quy cách. Giữ lexical evidence, attribute validation và quyền xác nhận của người dùng giúp hạn chế rủi ro.'],
    ['Độ chính xác hiện tại có đại diện production không?', 'Không. Report Phase 3 ghi 96,08% Accuracy@1 trên 153 query test của benchmark closed-set tổng hợp. Cần nhãn người kiểm duyệt, open-set và catalog thật để kết luận rộng hơn.'],
    ['SBERT hay E5 là model đang dùng?', 'SBERT là nghiên cứu nền được khảo sát. application-dev.yml hiện cấu hình multilingual-e5-small cho embedding, gte-multilingual-reranker-base cho reranking. Không tuyên bố đã fine-tune riêng.'],
    ['Open-set khác closed-set thế nào?', 'Closed-set hiện giả định query có đích trong catalog. Open-set cần xử lý cả trường hợp không có mặt hàng phù hợp, đánh giá quyết định từ chối/không khớp; hiện chưa đủ bằng chứng cho khả năng này.']
  ];
  answers.forEach(([question, answer]) => { add(question, 'Heading2'); add(answer); });
  body.push('<w:sectPr><w:footerReference w:type="default" r:id="footer"/><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="970" w:right="1020" w:bottom="970" w:left="1020" w:header="400" w:footer="400"/></w:sectPr>');
  const declaration = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>';
  const wordNamespace = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
  const relNamespace = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships';
  const packageRelNamespace = 'http://schemas.openxmlformats.org/package/2006/relationships';
  zip.file('[Content_Types].xml', declaration + '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/></Types>');
  zip.file('_rels/.rels', declaration + `<Relationships xmlns="${packageRelNamespace}"><Relationship Id="document" Type="${relNamespace}/officeDocument" Target="word/document.xml"/></Relationships>`);
  zip.file('word/document.xml', declaration + `<w:document xmlns:w="${wordNamespace}" xmlns:r="${relNamespace}"><w:body>${body.join('')}</w:body></w:document>`);
  const relationships = references.map(reference => `<Relationship Id="ref${reference.id}" Type="${relNamespace}/hyperlink" Target="${xml(reference.url)}" TargetMode="External"/>`).join('');
  zip.file('word/_rels/document.xml.rels', declaration + `<Relationships xmlns="${packageRelNamespace}"><Relationship Id="styles" Type="${relNamespace}/styles" Target="styles.xml"/><Relationship Id="footer" Type="${relNamespace}/footer" Target="footer1.xml"/>${relationships}</Relationships>`);
  const style = (id, size, color, bold = false, keep = false, before = 0) => `<w:style w:type="paragraph" w:styleId="${id}"><w:name w:val="${id}"/><w:basedOn w:val="Normal"/><w:pPr>${keep ? '<w:keepNext/>' : ''}<w:spacing w:before="${before}" w:after="110"/>${id === 'Callout' ? '<w:shd w:val="clear" w:fill="EAF4F2"/>' : ''}</w:pPr><w:rPr><w:sz w:val="${size}"/><w:color w:val="${color}"/>${bold ? '<w:b/>' : ''}</w:rPr></w:style>`;
  const styles = [
    '<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>',
    style('Title', 58, colors.ink, true, true, 440), style('Subtitle', 22, colors.teal, false, true, 130),
    style('Heading1', 38, colors.ink, true, true, 170), style('Heading2', 25, colors.teal, true, true, 120),
    style('Small', 19, colors.muted), style('Source', 17, colors.muted),
    style('Callout', 22, colors.ink, true), style('Reference', 22, colors.ink, true, true, 130)
  ].join('');
  zip.file('word/styles.xml', declaration + `<w:styles xmlns:w="${wordNamespace}"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial"/><w:sz w:val="24"/><w:color w:val="${colors.ink}"/><w:lang w:val="vi-VN"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="130" w:line="280" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults>${styles}</w:styles>`);
  zip.file('word/footer1.xml', declaration + `<w:ftr xmlns:w="${wordNamespace}"><w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:rPr><w:sz w:val="17"/><w:color w:val="${colors.muted}"/></w:rPr><w:t xml:space="preserve">Material Goods Matching Engine  |  Trang </w:t></w:r><w:fldSimple w:instr="PAGE"/></w:p></w:ftr>`);
  fs.writeFileSync(SCRIPT_FILE, await zip.generateAsync({ type: 'nodebuffer', compression: 'DEFLATE' }));
  fs.writeFileSync(path.join(PREVIEW, 'script-preview.md'), scripts.map((script, index) => `# Slide ${index + 1}: ${script.title}\n\n${script.duration}\n\n${script.paragraphs.join('\n\n')}\n\nLưu ý: ${script.caution}`).join('\n\n'), 'utf8');
}

function buildSlides() {
  {
    const slide = newSlide(0, 'Material Goods Matching Engine • Báo cáo tiến độ đồ án ngành Khoa học máy tính',
      'Nguồn nội bộ: Báo cáo kỹ thuật, mục 1–2; MaterialMatchingGrpcServiceImpl. Ví dụ trên slide là minh họa.');
    pill(slide, 'MÔ TẢ TRÊN CHỨNG TỪ', 0.6, 2.18, 2.8);
    box(slide, 0.6, 2.72, 3.5, 1.64, colors.white, colors.line, true);
    text(slide, '“but bi thien long\nxanh 0.5mm”', 0.86, 2.99, 2.98, 0.88, { fontSize: 24, bold: true });
    text(slide, 'Tên tự do • thiếu dấu • có quy cách', 0.86, 4.02, 2.98, 0.21, { fontSize: 11.5, color: colors.muted });
    line(slide, 4.15, 3.52, 0.43, 0, colors.teal, true);
    box(slide, 4.65, 2.72, 3.18, 1.64, colors.ink, colors.ink, true);
    text(slide, 'MATCHING ENGINE', 4.9, 3.03, 2.68, 0.35, { fontSize: 18, bold: true, color: colors.white, align: 'center' });
    text(slide, 'Truy hồi → xếp hạng\nĐúng nguồn • đúng công ty', 4.9, 3.57, 2.68, 0.51, { fontSize: 12.5, color: 'E1EEEE', align: 'center' });
    line(slide, 7.9, 3.52, 0.43, 0, colors.teal, true);
    pill(slide, 'DANH MỤC DOANH NGHIỆP', 8.42, 2.18, 3.16);
    box(slide, 8.42, 2.72, 4.3, 1.64, colors.pale, colors.line, true);
    text(slide, 'Bút bi Thiên Long TL-027', 8.67, 3.02, 3.8, 0.5, { fontSize: 21, bold: true });
    text(slide, 'Màu xanh • đầu 0,5 mm', 8.67, 3.67, 3.8, 0.39, { fontSize: 18, color: colors.teal });
    box(slide, 0.6, 4.81, 12.12, 0.84, colors.lightBlue, colors.lightBlue, true);
    text(slide, 'Top-1 điền sẵn  +  tối đa 4 lựa chọn khác  →  Người dùng xác nhận',
      0.9, 5.04, 11.52, 0.36, { fontSize: 22, bold: true, align: 'center' });
    const labels = ['Nhu cầu: giảm đối chiếu lặp lại', 'Thách thức: tên gọi không đồng nhất', 'Giá trị: NLP × truy hồi × nghiệp vụ'];
    labels.forEach((label, index) => text(slide, label, 0.6 + index * 4.15, 6.02, 3.82, 0.42,
      { fontSize: 13.4, color: colors.muted, align: 'center' }));
  }
  {
    const slide = newSlide(1, 'Ba loại sai khác cần xử lý đồng thời, không chỉ tăng độ giống chuỗi.',
      'Nguồn: Technical report §2; CandidateUnionService, TokenSetRetriever, FuzzyRetriever. Ví dụ minh họa; cơ sở [1], [2].');
    const cards = [
      { x: 0.6, number: '01', title: 'Biến thể ngôn ngữ', example: 'but bi xanh\n↔ Bút bi màu xanh', detail: 'Thiếu dấu • viết tắt • đồng nghĩa', fill: colors.pale, accent: colors.teal },
      { x: 4.75, number: '02', title: 'Quy cách phân biệt', example: 'Bút bi 0,5 mm\n≠ Bút bi 0,7 mm', detail: 'Gần nghĩa nhưng khác sản phẩm', fill: colors.lightAmber, accent: colors.amber },
      { x: 8.9, number: '03', title: 'Phạm vi danh mục', example: 'Cùng một tên hàng\n≠ cùng doanh nghiệp', detail: 'Lọc theo source + CompanyID', fill: colors.lightBlue, accent: colors.blue }
    ];
    cards.forEach(card => {
      box(slide, card.x, 2.23, 3.82, 2.58, card.fill, card.fill, true);
      text(slide, card.number, card.x + 0.24, 2.43, 0.5, 0.35, { fontSize: 16, color: card.accent, bold: true });
      text(slide, card.title, card.x + 0.24, 2.98, 3.34, 0.34, { fontSize: 21, bold: true });
      text(slide, card.example, card.x + 0.24, 3.51, 3.34, 0.75, { fontSize: 20, color: card.accent });
      text(slide, card.detail, card.x + 0.24, 4.42, 3.34, 0.2, { fontSize: 11.5, color: colors.muted });
    });
    text(slide, 'BASELINE HIỆN CÓ', 0.65, 5.17, 2.2, 0.25, { fontSize: 11, bold: true, color: colors.teal });
    text(slide, 'Exact  /  Jaccard  /  Levenshtein  →  giữ max(score)', 3.05, 5.07, 9.4, 0.44, { fontSize: 22, bold: true });
    line(slide, 0.65, 5.75, 12.02);
    text(slide, 'Giới hạn: thiên về bề mặt chuỗi; chưa đủ cho ít trùng từ và xung đột quy cách.',
      0.65, 5.99, 12, 0.42, { fontSize: 17.5, color: colors.muted });
  }
  {
    const slide = newSlide(2, 'So sánh định tính từ cơ sở phương pháp — không phải kết quả benchmark của đồ án.',
      '[1] Broder, 1997 • [2] Levenshtein, 1965/1966 • [3] Robertson & Zaragoza, 2009 • [4] SBERT, 2019 • [8] E5, 2024');
    const columns = [{ x: 0.6, width: 2.82 }, { x: 3.42, width: 4.37 }, { x: 7.79, width: 4.93 }];
    box(slide, 0.6, 2.17, 12.12, 0.5, colors.ink);
    ['PHƯƠNG PHÁP', 'ƯU ĐIỂM / PHÙ HỢP', 'HẠN CHẾ'].forEach((label, index) => text(slide,
      label, columns[index].x + 0.18, 2.28, columns[index].width - 0.36, 0.24,
      { fontSize: 11, bold: true, color: colors.white }));
    const rows = [
      ['Exact', 'Mã / tên trùng sau chuẩn hóa', 'Không nhận ra cách gọi khác'],
      ['Jaccard [1]', 'Tập token; ít phụ thuộc thứ tự', 'Không hiểu đồng nghĩa'],
      ['Levenshtein [2]', 'Sai chính tả, thiếu / thừa ký tự', 'Xa nhau về chữ → khó gần nhau về nghĩa'],
      ['BM25 [3]', 'Từ khóa hiếm, mã hàng; có chỉ mục', 'Phụ thuộc từ xuất hiện trong văn bản'],
      ['Embedding [4, 8]', 'Gần nghĩa dù ít từ trùng nhau', 'Có thể nhầm quy cách; cần suy luận model']
    ];
    rows.forEach((row, rowIndex) => {
      const rowY = 2.67 + rowIndex * 0.64;
      box(slide, 0.6, rowY, 12.12, 0.64, rowIndex % 2 === 0 ? colors.white : colors.light);
      box(slide, 0.6, rowY, 0.045, 0.64, rowIndex < 3 ? colors.blue : colors.teal);
      row.forEach((content, columnIndex) => text(slide, content,
        columns[columnIndex].x + 0.18, rowY + 0.1, columns[columnIndex].width - 0.36, 0.44,
        { fontSize: columnIndex === 0 ? 16.5 : 15.2, bold: columnIndex === 0 }));
    });
    box(slide, 0.6, 6.1, 12.12, 0.45, colors.pale, colors.pale, true);
    text(slide, 'Hướng lựa chọn: giữ bằng chứng lexical, bổ sung ngữ nghĩa — rồi kiểm tra thuộc tính.',
      0.8, 6.19, 11.72, 0.26, { fontSize: 15.5, bold: true, color: colors.teal, align: 'center' });
  }
  {
    const slide = newSlide(3, 'Hướng tiếp cận đã hiện thực trong code: hybrid + ràng buộc nghiệp vụ + rerank có điều kiện.',
      '[5] Cormack et al., SIGIR 2009 • [6] Nogueira & Cho, arXiv 2019 • [7] BEIR, NeurIPS 2021 • [9] mGTE, EMNLP 2024');
    box(slide, 0.6, 2.75, 1.22, 0.75, colors.ink, colors.ink, true);
    text(slide, 'Query', 0.72, 2.97, 0.98, 0.3, { fontSize: 17, color: colors.white, bold: true, align: 'center' });
    line(slide, 1.85, 3.12, 0.17, 0, colors.teal);
    line(slide, 2.02, 2.65, 0, 0.95, colors.teal);
    line(slide, 2.02, 2.65, 0.26, 0, colors.teal, true);
    line(slide, 2.02, 3.6, 0.26, 0, colors.teal, true);
    box(slide, 2.34, 2.31, 1.6, 0.68, colors.lightBlue, colors.lightBlue, true);
    text(slide, 'BM25', 2.45, 2.5, 1.38, 0.28, { fontSize: 17, bold: true, align: 'center' });
    box(slide, 2.34, 3.26, 1.6, 0.68, colors.pale, colors.pale, true);
    text(slide, 'Vector', 2.45, 3.45, 1.38, 0.28, { fontSize: 17, bold: true, align: 'center' });
    line(slide, 3.97, 2.65, 0.22, 0, colors.teal);
    line(slide, 3.97, 3.6, 0.22, 0, colors.teal);
    line(slide, 4.19, 2.65, 0, 0.95, colors.teal);
    line(slide, 4.19, 3.12, 0.2, 0, colors.teal, true);
    box(slide, 4.46, 2.68, 1.63, 0.89, colors.ink, colors.ink, true);
    text(slide, 'RRF [5]', 4.58, 2.81, 1.39, 0.3, { fontSize: 18, color: colors.white, bold: true, align: 'center' });
    text(slide, 'Σ 1 / (k + rank)', 4.57, 3.19, 1.41, 0.18, { fontSize: 11, color: 'D8EAEA', align: 'center' });
    line(slide, 6.15, 3.12, 0.28, 0, colors.teal, true);
    box(slide, 6.5, 2.68, 1.69, 0.89, colors.lightAmber, colors.lightAmber, true);
    text(slide, 'Kiểm tra\nthuộc tính', 6.6, 2.84, 1.49, 0.56, { fontSize: 16, bold: true, align: 'center' });
    line(slide, 8.25, 3.12, 0.28, 0, colors.teal, true);
    box(slide, 8.6, 2.68, 2.08, 0.89, colors.pale, colors.pale, true);
    text(slide, 'Cross-encoder', 8.72, 2.82, 1.84, 0.29, { fontSize: 16, bold: true, align: 'center' });
    text(slide, 'Khi còn mơ hồ [6, 9]', 8.72, 3.21, 1.84, 0.17, { fontSize: 10.5, color: colors.teal, align: 'center' });
    line(slide, 10.74, 3.12, 0.28, 0, colors.teal, true);
    box(slide, 11.09, 2.68, 1.63, 0.89, colors.ink, colors.ink, true);
    text(slide, 'Top-5', 11.2, 2.93, 1.41, 0.38, { fontSize: 20, bold: true, color: colors.white, align: 'center' });
    text(slide, 'Bảo vệ exact trong tập ứng viên • Lọc đúng doanh nghiệp • Người dùng xác nhận',
      0.65, 4.12, 12.02, 0.3, { fontSize: 14, color: colors.teal, bold: true, align: 'center' });
    const studies = [
      ['HYBRID / BEIR [7]', 'Tín hiệu bổ sung nhau\nĐổi lại: pipeline phức tạp hơn'],
      ['RRF / SIGIR [5]', 'Không cần đồng nhất thang điểm\nKhông tự hiểu quy cách'],
      ['CROSS-ENCODER [6]', 'Đọc chung query–candidate\nĐổi lại: tăng chi phí suy luận']
    ];
    studies.forEach(([heading, body], index) => {
      const left = 0.6 + index * 4.15;
      box(slide, left, 4.7, 3.82, 1.13, colors.white, colors.line, true);
      text(slide, heading, left + 0.18, 4.85, 3.46, 0.19, { fontSize: 11, bold: true, color: colors.teal });
      text(slide, body, left + 0.18, 5.18, 3.46, 0.46, { fontSize: 14, color: colors.muted });
    });
    box(slide, 0.6, 6.05, 12.12, 0.51, colors.lightAmber, colors.lightAmber, true);
    text(slide, 'Khoảng trống ứng dụng: tiếng Việt + quy cách; thiếu bằng chứng open-set trên nhãn người kiểm duyệt.',
      0.79, 6.16, 11.74, 0.28, { fontSize: 14.3, color: colors.amber, bold: true });
  }
  {
    const slide = newSlide(4, 'Mục tiêu nghiên cứu là các tiêu chí cần kiểm chứng, không phải lời khẳng định đã đạt trên production.',
      'Nguồn nội bộ: Technical report §2; benchmark v1; HybridMaterialSearchService; online-semantic-search-evaluation.md.');
    box(slide, 0.6, 2.2, 12.12, 0.79, colors.ink, colors.ink, true);
    text(slide, 'Top-5 đúng ngữ nghĩa • đúng quy cách • đúng doanh nghiệp',
      0.87, 2.37, 11.58, 0.44, { fontSize: 24, bold: true, color: colors.white, align: 'center' });
    const objectives = [
      ['01 / CHẤT LƯỢNG', 'Lexical ↔ Hybrid + ablation', 'Accuracy@1 • Recall@5\nMRR@5 • NDCG@5'],
      ['02 / AN TOÀN', 'Bảo vệ exact & phạm vi', 'Xung đột thuộc tính • fallback\nĐo p95 và độ trễ batch'],
      ['03 / KHÁI QUÁT HÓA', 'Từ local đến dữ liệu thật', 'Nhãn có người kiểm duyệt\nĐánh giá mức chấp nhận gợi ý']
    ];
    objectives.forEach(([heading, title, body], index) => {
      const left = 0.6 + index * 4.15;
      box(slide, left, 3.28, 3.82, 1.82, colors.white, colors.line, true);
      text(slide, heading, left + 0.2, 3.47, 3.42, 0.21, { fontSize: 11, color: colors.teal, bold: true });
      text(slide, title, left + 0.2, 3.96, 3.42, 0.32, { fontSize: 18.5, bold: true });
      text(slide, body, left + 0.2, 4.45, 3.42, 0.5, { fontSize: 13.5, color: colors.muted });
    });
    text(slide, 'TRONG PHẠM VI', 0.65, 5.52, 5.66, 0.23, { fontSize: 11, bold: true, color: colors.teal });
    text(slide, 'Văn bản tiếng Việt • catalog theo tenant\nTruy hồi, xếp hạng • người dùng xác nhận',
      0.65, 5.94, 5.66, 0.53, { fontSize: 16 });
    line(slide, 6.51, 5.52, 0, 0.93);
    text(slide, 'KHÔNG ĐẶT MỤC TIÊU', 6.83, 5.52, 5.66, 0.23, { fontSize: 11, bold: true, color: colors.muted });
    text(slide, 'OCR / nhận dạng ảnh • tự quyết định mapping\nHuấn luyện mô hình nền từ đầu',
      6.83, 5.94, 5.66, 0.53, { fontSize: 16, color: colors.muted });
  }
  {
    const slide = newSlide(5, 'Phân biệt dữ liệu đánh giá, phần đã thực hiện và các hướng chưa có kết luận.',
      'Nguồn: benchmark/datasets/v1/manifest.json; Phase 3 summary report; hybrid-verification; online-evaluation.');
    const positions = [0.6, 4.75, 8.9];
    positions.forEach((left, index) => box(slide, left, 2.23, 3.82, 3.75,
      index === 2 ? colors.lightAmber : index === 1 ? colors.pale : colors.white, colors.line, true));
    pill(slide, 'DỮ LIỆU HIỆN CÓ', 0.82, 2.45, 2.3, colors.lightBlue, colors.blue);
    text(slide, '5.619 dòng nguồn', 0.82, 3.05, 3.38, 0.4, { fontSize: 23, bold: true });
    text(slide, '↓', 0.82, 3.51, 3.38, 0.36, { fontSize: 21, color: colors.teal });
    text(slide, '875 query + catalog giả', 0.82, 3.99, 3.38, 0.34, { fontSize: 18.5, bold: true });
    text(slide, 'Train / Dev / Test\n556 / 166 / 153', 0.82, 4.56, 3.38, 0.56, { fontSize: 16, color: colors.muted });
    text(slide, 'Closed-set • nhãn tổng hợp\nKhông phải nhãn người kiểm duyệt', 0.82, 5.43, 3.38, 0.36, { fontSize: 11.5, color: colors.amber, bold: true });
    pill(slide, 'ĐÃ THỰC HIỆN / LOCAL', 4.97, 2.45, 2.98);
    const done = ['Baseline lexical', 'BM25 + vector + RRF', 'Thuộc tính + reranker', 'Benchmark và ablation'];
    done.forEach((content, index) => {
      box(slide, 4.99, 3.16 + index * 0.57, 0.075, 0.075, colors.teal);
      text(slide, content, 5.19, 3.06 + index * 0.57, 3.05, 0.32, { fontSize: 18 });
    });
    text(slide, 'Có code và report đánh giá local', 4.97, 5.48, 3.38, 0.26, { fontSize: 11.5, color: colors.teal, bold: true });
    pill(slide, 'NGHIÊN CỨU TIẾP', 9.12, 2.45, 2.56, colors.white, colors.amber);
    const future = ['Nhãn thật & open-set', 'Kiểm chứng rollout staged', 'Đánh giá người dùng / A/B', 'Feedback → LTR dài hạn'];
    future.forEach((content, index) => {
      box(slide, 9.14, 3.16 + index * 0.57, 0.075, 0.075, colors.amber);
      text(slide, content, 9.34, 3.06 + index * 0.57, 3.05, 0.32, { fontSize: 17.4 });
    });
    text(slide, 'Chưa có kết luận hiệu quả thực tế', 9.12, 5.48, 3.38, 0.26, { fontSize: 11.5, color: colors.amber, bold: true });
    text(slide, 'Không suy rộng benchmark tổng hợp thành độ chính xác production hoặc hoàn tất rollout.',
      0.65, 6.23, 12.02, 0.29, { fontSize: 16, bold: true, color: colors.muted, align: 'center' });
  }
}

async function main() {
  fs.mkdirSync(PREVIEW, { recursive: true });
  buildSlides();
  const outside = layoutRecords.filter(item => item.x < 0 || item.y < 0 ||
    item.x + item.width > 13.334 || item.y + item.height > 7.501);
  if (outside.length) { throw new Error(`Out-of-bounds shapes: ${JSON.stringify(outside)}`); }
  await pptx.writeFile({ fileName: PPTX_FILE });
  await writeScriptDocument();
  fs.writeFileSync(path.join(PREVIEW, 'layout.json'), JSON.stringify(layoutRecords, null, 2), 'utf8');
  const audit = scripts.map((script, index) => ({ slide: index + 1, title: script.title,
    speechUnits: script.paragraphs.join(' ').split(/\s+/u).length, duration: script.duration, refs: script.refs }));
  fs.writeFileSync(path.join(PREVIEW, 'content-audit.json'), JSON.stringify({ date: REVIEW_DATE, references, evidence, slides: audit }, null, 2), 'utf8');
  console.log(JSON.stringify({ pptx: PPTX_FILE, script: SCRIPT_FILE, slides: scripts.length, references: references.length, speech: audit }, null, 2));
}

main().catch(error => { console.error(error); process.exitCode = 1; });
